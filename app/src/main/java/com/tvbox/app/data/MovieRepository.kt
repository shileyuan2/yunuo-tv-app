package com.tvbox.app.data

import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.WatchHistoryItem
import com.tvbox.app.domain.normalizeResumeTitle
import com.tvbox.app.domain.resumeEpisodeIndex
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PagedMovies
import com.tvbox.app.domain.isBlockedMovie
import com.tvbox.app.domain.PlaySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

data class MultiSourceSearchUpdate(
    val movies: List<Movie>,
    val completedSources: Int,
    val totalSources: Int,
    val successfulSources: Int,
)

data class MovieDetailUpdate(
    val movie: Movie,
    val completedSources: Int,
    val totalSources: Int,
)

interface MovieRepository {
    val apiLines: List<ApiLine>
    fun updateCustomApiLines(customApiLines: List<ApiLine>)
    /** Conflux 扩展源总开关：关掉后扩展源从所有列表里消失，内置/自定义源不受影响。 */
    fun setConfluxSourcesEnabled(enabled: Boolean) = Unit
    fun replaceDefaultApiLines(defaultApiLines: List<ApiLine>) = Unit
    suspend fun getCategories(apiLineId: String): List<Category>
    /** 强制回源刷新分类并写缓存（片库预热用，不等缓存过期）。 */
    suspend fun refreshCategories(apiLineId: String)
    suspend fun getMovies(apiLineId: String, page: Int, typeId: Int? = null, keyword: String? = null): PagedMovies
    suspend fun getHomeCatalogMovies(apiLineId: String, page: Int): PagedMovies =
        getMovies(apiLineId = apiLineId, page = page, typeId = homeCatalogTypeId(apiLineId))

    suspend fun probeHomeCatalog(apiLineId: String): PagedMovies = getHomeCatalogMovies(apiLineId, page = 1)

    suspend fun getMoviesByTypeIds(apiLineId: String, page: Int, typeIds: List<Int>): PagedMovies
    suspend fun getDetail(apiLineId: String, id: Int): Movie?
    suspend fun getResumeDetail(apiLineId: String, id: Int): Movie? = getDetail(apiLineId, id)

    /** Conflux 扩展源的播放地址是按集现取的；其他源原样返回。 */
    suspend fun prepareEpisode(movie: Movie, sourceIndex: Int, episodeIndex: Int): Movie = movie

    fun findResumeSources(item: WatchHistoryItem): Flow<Movie> = flow {
        val apiLineId = item.playedApiLineId ?: item.apiLineId
        val movieId = item.playedMovieId ?: item.movieId
        getResumeDetail(apiLineId, movieId)?.withResumeSources(item)?.let { emit(it) }
    }

    fun searchProgressively(
        apiLineId: String,
        page: Int,
        keyword: String,
        retryUnavailableSources: Boolean = false,
    ): Flow<MultiSourceSearchUpdate> = flow {
        val result = getMovies(apiLineId = apiLineId, page = page, keyword = keyword)
        emit(MultiSourceSearchUpdate(result.movies, completedSources = 1, totalSources = 1, successfulSources = 1))
    }

    fun getDetailProgressively(apiLineId: String, id: Int): Flow<MovieDetailUpdate> = flow {
        getDetail(apiLineId = apiLineId, id = id)?.let { movie ->
            emit(MovieDetailUpdate(movie, completedSources = 1, totalSources = 1))
        }
    }
}

class DefaultMovieRepository(
    private val builtInApiLines: List<ApiLine> = ApiLines.defaults,
    private val apiFactory: (String) -> MacCmsApi = MacCmsNetwork::api,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val conflux: com.tvbox.app.conflux.ConfluxSource? = null,
) : MovieRepository {
    @Volatile private var customApiLines: List<ApiLine> = emptyList()
    @Volatile private var confluxSourcesEnabled: Boolean = true
    @Volatile private var defaultApiLines: List<ApiLine> = builtInApiLines
    private val categoriesCache = TimedLruCache<List<Category>>(maxEntries = 24)
    private val moviesCache = TimedLruCache<PagedMovies>(maxEntries = 80)
    private val detailsCache = TimedLruCache<Movie?>(maxEntries = 60)
    private val sourceHealth = SourceHealthTracker(nowMs)
    /** 缓存命中但已经放旧了，用这个 scope 在后台静默回源刷新，不阻塞界面。 */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val apiLines: List<ApiLine>
        get() = (defaultApiLines + customApiLines + conflux?.apiLines().orEmpty())
            .distinctBy { it.id }
            // 源级黑名单在最外层生效：搜索、首页、源切换、接口管理都看不到这些源
            // 扩展源（conflux:）不走黑名单，它的内容由扩展脚本自己决定
            .filter { line ->
                if (line.id.startsWith("conflux:")) confluxSourcesEnabled
                else !com.tvbox.app.data.SourceBlocklist.isBlocked(line.name, line.baseUrls)
            }

    override fun replaceDefaultApiLines(defaultApiLines: List<ApiLine>) {
        if (defaultApiLines.isNotEmpty()) this.defaultApiLines = defaultApiLines.toList()
    }

    override fun setConfluxSourcesEnabled(enabled: Boolean) {
        confluxSourcesEnabled = enabled
    }

    override fun updateCustomApiLines(customApiLines: List<ApiLine>) {
        this.customApiLines = customApiLines
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.baseUrls.isNotEmpty() }
            .distinctBy { it.id }
    }

    override suspend fun getCategories(apiLineId: String): List<Category> = withContext(Dispatchers.IO) {
        conflux?.takeIf { it.handles(apiLineId) }?.let { source ->
            return@withContext runCatching { source.categories(apiLineId) }.getOrDefault(emptyList())
        }
        val line = requireLine(apiLineId)
        val key = "categories:${line.cacheIdentity}"
        val siteKey = "site:${line.cacheIdentity}"
        categoriesCache.get(key, nowMs())?.let { return@withContext it }
        SiteCache.read(siteKey, key, categoryListSerializer, SiteCache.STALE_LIST_MS)?.let { hit ->
            categoriesCache.put(key, hit.value, nowMs() + MOVIES_CACHE_TTL_MS)
            if (hit.isStale(nowMs())) {
                refreshScope.launch { runCatching { refreshCategories(line, siteKey, key) } }
            }
            return@withContext hit.value
        }
        val categories = withFallback(line) { api ->
            api.getVod(action = "list").categories.mapNotNull { it.toDomainOrNull() }
        }
        categoriesCache.put(key, categories, nowMs() + MOVIES_CACHE_TTL_MS)
        SiteCache.write(siteKey, key, categories, categoryListSerializer)
        categories
    }

    override suspend fun refreshCategories(apiLineId: String) = withContext(Dispatchers.IO) {
        if (conflux?.handles(apiLineId) == true) return@withContext
        val line = requireLine(apiLineId)
        refreshCategories(line, "site:${line.cacheIdentity}", "categories:${line.cacheIdentity}")
    }

    override suspend fun getMovies(apiLineId: String, page: Int, typeId: Int?, keyword: String?): PagedMovies = withContext(Dispatchers.IO) {        val line = requireLine(apiLineId)
        loadMovies(line = line, page = page, typeId = typeId, keyword = keyword)
    }

    override suspend fun getHomeCatalogMovies(apiLineId: String, page: Int): PagedMovies = withContext(Dispatchers.IO) {
        loadMovies(
            line = requireLine(apiLineId),
            page = page,
            typeId = homeCatalogTypeId(apiLineId),
            allowCachedEmpty = page > 1,
        )
    }

    override suspend fun probeHomeCatalog(apiLineId: String): PagedMovies = withContext(Dispatchers.IO) {
        loadMovies(
            line = requireLine(apiLineId),
            page = 1,
            typeId = homeCatalogTypeId(apiLineId),
            bypassCache = true,
        )
    }

    override suspend fun getMoviesByTypeIds(apiLineId: String, page: Int, typeIds: List<Int>): PagedMovies = withContext(Dispatchers.IO) {
        val line = requireLine(apiLineId)
        val distinctTypeIds = typeIds
            .filter { it > 0 }
            .distinct()

        if (distinctTypeIds.isEmpty()) {
            return@withContext getMovies(apiLineId = apiLineId, page = page)
        }

        if (distinctTypeIds.size == 1) {
            return@withContext getMovies(apiLineId = apiLineId, page = page, typeId = distinctTypeIds.single())
        }

        val requestedPage = page.coerceAtLeast(1)
        val results = coroutineScope {
            distinctTypeIds.map { typeId ->
                async {
                    try {
                        Result.success(
                            loadMovies(line = line, page = requestedPage, typeId = typeId),
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        Result.failure(error)
                    }
                }
            }.awaitAll()
        }

        val pages = results.mapNotNull { it.getOrNull() }
        if (pages.isEmpty()) {
            throw results.firstNotNullOfOrNull { it.exceptionOrNull() }
                ?: IllegalStateException("分类数据加载失败")
        }

        val movies = pages
            .flatMap { it.movies }
            .distinctBy { "${it.apiLineId}-${it.id}" }

        PagedMovies(
            page = requestedPage,
            pageCount = pages.maxOfOrNull { it.pageCount }?.coerceAtLeast(1) ?: 1,
            total = pages.sumOf { it.total },
            apiLine = line,
            categories = pages
                .flatMap { it.categories }
                .distinctBy { it.id },
            movies = movies,
        )
    }

    override suspend fun getDetail(apiLineId: String, id: Int): Movie? {
        return getDetailProgressively(apiLineId = apiLineId, id = id).lastOrNull()?.movie
    }

    override suspend fun getResumeDetail(apiLineId: String, id: Int): Movie? = withContext(Dispatchers.IO) {
        require(apiLines.any { it.id == apiLineId }) { "原影视接口已不可用，请从搜索重新打开影片" }
        loadPrimaryDetail(apiLineId, id, bypassCache = true)
    }

    override fun findResumeSources(item: WatchHistoryItem): Flow<Movie> = channelFlow {
        val available = apiLines.distinctBy { it.id }
        val playedLineId = item.playedApiLineId
        val legacyLine = if (playedLineId == null) {
            available.singleOrNull { it.name == item.sourceName }
        } else null
        val primaryLine = available.firstOrNull { it.id == (playedLineId ?: legacyLine?.id ?: item.apiLineId) }
        val primaryId = item.playedMovieId?.takeIf { playedLineId != null }
            ?: item.movieId.takeIf { primaryLine?.id == item.apiLineId }
        val primary = primaryLine?.let { line ->
            tryResumeSource {
                withContext(Dispatchers.IO) {
                    if (primaryId != null) loadPrimaryDetail(line.id, primaryId, bypassCache = true)
                    else findExactResumeMovie(line, item, item.movieYear)
                }
            }?.takeIf { it.isResumeMovie(item.movieName, item.movieYear) }
        }
        val match = primary?.withResumeSources(item)
        if (match != null) send(match)
        val year = item.movieYear?.takeIf { it.isNotBlank() } ?: primary?.year
        val alternatives = available
            .filterNot { match != null && it.id == primaryLine.id }
            .sortedWith(compareByDescending<ApiLine> { it.id == item.apiLineId }
                .thenByDescending { sourceHealth.score(it.id) })
        val semaphore = Semaphore(MAX_PARALLEL_SOURCE_REQUESTS)
        for (line in alternatives) {
            launch {
                val candidate = semaphore.withPermit {
                    tryResumeSource {
                        withContext(Dispatchers.IO) {
                            val original = if (line.id == item.apiLineId &&
                                (line.id != primaryLine?.id || primaryId != item.movieId)
                            ) {
                                try {
                                    loadPrimaryDetail(line.id, item.movieId, bypassCache = true)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }?.takeIf { it.isResumeMovie(item.movieName, year) }?.withResumeSources(item)
                            } else null
                            original ?: findExactResumeMovie(line, item, year)
                        }
                    }
                }
                if (candidate != null) send(candidate)
            }
        }
    }

    override fun searchProgressively(
        apiLineId: String,
        page: Int,
        keyword: String,
        retryUnavailableSources: Boolean,
    ): Flow<MultiSourceSearchUpdate> = channelFlow {
        val requestedPage = page.coerceAtLeast(1)
        val lines = prioritizedLines(apiLineId, includeCoolingDown = retryUnavailableSources)
        if (lines.isEmpty()) {
            trySend(MultiSourceSearchUpdate(emptyList(), completedSources = 1, totalSources = 1, successfulSources = 0))
            return@channelFlow
        }

        val semaphore = Semaphore(MAX_PARALLEL_SOURCE_REQUESTS)
        val updatesMutex = Mutex()
        val completedMovies = mutableMapOf<String, List<Movie>>()
        var completedSources = 0
        var successfulSources = 0

        coroutineScope {
            lines.map { line ->
                async {
                    val startedAtMs = nowMs()
                    var completedNormally = true
                    val result = try {
                        semaphore.withPermit {
                            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                                loadMovies(line = line, page = requestedPage, keyword = keyword).movies
                            } ?: run {
                                completedNormally = false
                                sourceHealth.recordFailure(line.id)
                                emptyList()
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        completedNormally = false
                        sourceHealth.recordFailure(line.id)
                        emptyList()
                    }
                    if (completedNormally) {
                        sourceHealth.recordSuccess(line.id, nowMs() - startedAtMs)
                    }

                    updatesMutex.withLock {
                        completedSources += 1
                        if (completedNormally) successfulSources += 1
                        completedMovies[line.id] = result
                        trySend(
                            MultiSourceSearchUpdate(
                                movies = mergeMovies(lines, completedMovies, keyword),
                                completedSources = completedSources,
                                totalSources = lines.size,
                                successfulSources = successfulSources,
                            ),
                        )
                    }
                }
            }.awaitAll()
        }
    }

    override fun getDetailProgressively(apiLineId: String, id: Int): Flow<MovieDetailUpdate> = channelFlow {
        val primary = withContext(Dispatchers.IO) {
            loadPrimaryDetail(apiLineId = apiLineId, id = id)
        } ?: return@channelFlow
        val lines = prioritizedLines(apiLineId)
        val primarySource = primary.toLinePlaySource()
        val sourceMutex = Mutex()
        val matchedSources = mutableMapOf<String, PlaySource>()
        var completedSources = 1

        trySend(
            MovieDetailUpdate(
                movie = primary.copy(playSources = listOfNotNull(primarySource)),
                completedSources = completedSources,
                totalSources = lines.size,
            ),
        )

        val semaphore = Semaphore(MAX_PARALLEL_SOURCE_REQUESTS)
        coroutineScope {
            lines
                .filterNot { it.id == primary.apiLineId }
                .map { line ->
                    async {
                        val startedAtMs = nowMs()
                        var completedNormally = true
                        val matched = try {
                            semaphore.withPermit {
                                val response = withTimeoutOrNull(DETAIL_SOURCE_TIMEOUT_MS) {
                                    Result.success(findSameMovie(line, primary.name)?.toLinePlaySource())
                                }
                                if (response == null) {
                                    completedNormally = false
                                    sourceHealth.recordFailure(line.id)
                                }
                                response?.getOrThrow()
                            }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                            completedNormally = false
                            sourceHealth.recordFailure(line.id)
                            null
                        }
                        if (completedNormally) {
                            sourceHealth.recordSuccess(line.id, nowMs() - startedAtMs)
                        }

                        sourceMutex.withLock {
                            completedSources += 1
                            matched?.let { matchedSources[line.id] = it }
                            val sources = buildList {
                                primarySource?.let(::add)
                                lines
                                    .filterNot { it.id == primary.apiLineId }
                                    .mapNotNull { matchedSources[it.id] }
                                    .forEach(::add)
                            }
                            trySend(
                                MovieDetailUpdate(
                                    movie = primary.copy(playSources = sources.ifEmpty { primary.playSources }),
                                    completedSources = completedSources,
                                    totalSources = lines.size,
                                ),
                            )
                        }
                    }
                }
                .awaitAll()
        }
    }

    private fun requireLine(apiLineId: String): ApiLine {
        return apiLines.firstOrNull { it.id == apiLineId }
            ?: throw IllegalArgumentException("影视来源已不可用")
    }

    private suspend fun <T> withFallback(
        line: ApiLine,
        block: suspend (MacCmsApi) -> T,
    ): T {
        var lastError: Throwable? = null
        for (baseUrl in line.baseUrls) {
            try {
                return block(apiFactory(baseUrl))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw lastError ?: IllegalStateException("线路不可用：${line.name}")
    }

    private suspend fun findExactResumeMovie(line: ApiLine, item: WatchHistoryItem, year: String?): Movie? {
        if (normalizeResumeTitle(item.movieName).isEmpty()) return null
        val matched = withFallback(line) { api ->
            api.getVod(action = "videolist", page = 1, keyword = item.movieName).list
                .mapNotNull { it.toDomainOrNull(line) }
                .filter { it.isResumeMovie(item.movieName, year) }
                .distinctBy { it.id }
        }.singleOrNull() ?: return null
        return loadPrimaryDetail(line.id, matched.id, bypassCache = true)
            ?.takeIf { it.isResumeMovie(item.movieName, year) }
            ?.withResumeSources(item)
    }

    private suspend fun tryResumeSource(request: suspend () -> Movie?): Movie? =
        try {
            withTimeoutOrNull(DETAIL_SOURCE_TIMEOUT_MS) { request() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private suspend fun findSameMovie(line: ApiLine, movieName: String): Movie? {
        val normalizedName = normalizeTitle(movieName)
        val candidates = withFallback(line) { api ->
            api.getVod(action = "videolist", page = 1, keyword = movieName)
                .list
                .mapNotNull { it.toDomainOrNull(line) }
        }
        val matched = candidates.firstOrNull { normalizeTitle(it.name) == normalizedName }
            ?: candidates.firstOrNull { candidate ->
                val normalizedCandidate = normalizeTitle(candidate.name)
                normalizedCandidate.isNotBlank() &&
                    (normalizedCandidate.contains(normalizedName) || normalizedName.contains(normalizedCandidate))
            }
            ?: return null

        return withFallback(line) { api ->
            api.getVod(action = "videolist", ids = matched.id.toString())
                .list
                .firstOrNull()
                ?.toDomainOrNull(line)
        }
    }

    private fun Movie.toLinePlaySource(): PlaySource? {
        val selected = playSources.getOrNull(preferredSourceIndex()) ?: return null
        if (selected.episodes.isEmpty()) return null
        return selected.copy(
            name = apiLineName,
            lineId = apiLineId,
            lineName = apiLineName,
            sourceName = selected.name,
        )
    }

    private fun normalizeTitle(title: String): String {
        return title
            .lowercase()
            .filter { it.isLetterOrDigit() }
    }

    override suspend fun prepareEpisode(movie: Movie, sourceIndex: Int, episodeIndex: Int): Movie {
        val source = conflux?.takeIf { it.handles(movie.apiLineId) } ?: return movie
        val url = runCatching { source.resolveEpisode(movie.apiLineId, movie, episodeIndex) }.getOrNull()
            ?: return movie
        return movie.copy(
            playSources = movie.playSources.mapIndexed { index, play ->
                if (index != sourceIndex) play else play.copy(
                    episodes = play.episodes.mapIndexed { epIndex, episode ->
                        if (epIndex == episodeIndex) episode.copy(url = url) else episode
                    },
                )
            },
        )
    }

    private suspend fun loadMovies(
        line: ApiLine,
        page: Int,
        typeId: Int? = null,
        keyword: String? = null,
        allowCachedEmpty: Boolean = true,
        bypassCache: Boolean = false,
    ): PagedMovies {
        val normalizedKeyword = keyword?.trim().orEmpty()
        conflux?.takeIf { it.handles(line.id) }?.let { source ->
            val paged = source.movies(line.id, page.coerceAtLeast(1), typeId, normalizedKeyword.takeIf { it.isNotBlank() })
            // 扩展源同样过一遍成人过滤，口径和 CMS 源一致
            return paged.copy(movies = paged.movies.filterNot { it.isBlockedMovie() })
        }
        val key = "movies:${line.cacheIdentity}:${page.coerceAtLeast(1)}:${typeId ?: "all"}:$normalizedKeyword"
        val siteKey = "site:${line.cacheIdentity}"
        // 整类快照：一个分类的所有已缓存页装在同一个文件里，跨设备一次请求拿全
        val snapKey = "snap:${line.cacheIdentity}:${typeId ?: "all"}:$normalizedKeyword"
        if (!bypassCache) {
            moviesCache.get(key, nowMs())
                ?.takeIf { allowCachedEmpty || it.movies.isNotEmpty() }
                ?.let { return it }
            SiteCache.read(siteKey, key, PagedMovies.serializer(), SiteCache.STALE_LIST_MS)
                ?.takeIf { allowCachedEmpty || it.value.movies.isNotEmpty() }
                ?.let { hit ->
                    moviesCache.put(key, hit.value, nowMs() + MOVIES_CACHE_TTL_MS)
                    if (hit.isStale(nowMs(), SiteCache.STALE_LIST_MS)) {
                        // 缓存先给用户用，网络上一份新数据在后台慢慢补，不卡切源
                        refreshScope.launch {
                            runCatching {
                                loadMovies(
                                    line = line,
                                    page = page,
                                    typeId = typeId,
                                    keyword = keyword,
                                    allowCachedEmpty = true,
                                    bypassCache = true,
                                )
                            }
                        }
                    }
                    return hit.value
                }
            if (normalizedKeyword.isBlank()) {
                val snap = SiteCache.readSnapshotPage(siteKey, snapKey, page.coerceAtLeast(1), SiteCache.STALE_LIST_MS)
                if (snap != null && (allowCachedEmpty || snap.movies.isNotEmpty())) {
                    val paged = PagedMovies(
                        page = page.coerceAtLeast(1),
                        pageCount = snap.pageCount,
                        total = snap.total,
                        apiLine = snap.apiLine,
                        categories = emptyList(),
                        movies = snap.movies,
                    )
                    moviesCache.put(key, paged, nowMs() + MOVIES_CACHE_TTL_MS)
                    if (snap.isStale(nowMs(), SiteCache.STALE_LIST_MS)) {
                        refreshScope.launch {
                            runCatching {
                                loadMovies(
                                    line = line,
                                    page = page,
                                    typeId = typeId,
                                    keyword = keyword,
                                    allowCachedEmpty = true,
                                    bypassCache = true,
                                )
                            }
                        }
                    }
                    return paged
                }
            }
        }
        val result = withFallback(line) { api ->
            api.getVod(
                action = "videolist",
                page = page.coerceAtLeast(1),
                typeId = typeId,
                keyword = normalizedKeyword.takeIf { it.isNotBlank() },
            ).toPagedMovies(line)
        }
        // 兜底再筛一遍：分类没标、但片名/简介露骨的照样挡在列表外面
        val filtered = result.copy(movies = result.movies.filterNot { it.isBlockedMovie() })
        moviesCache.put(key, filtered, nowMs() + MOVIES_CACHE_TTL_MS)
        // 空结果不落盘、不入快照：否则以后会命中空缓存，片库闪一下空白再去回源
        if (filtered.movies.isNotEmpty()) {
            SiteCache.write(siteKey, key, filtered, PagedMovies.serializer())
            if (normalizedKeyword.isBlank()) SiteCache.mergeSnapshot(siteKey, snapKey, filtered)
        }
        return filtered
    }

    private suspend fun loadPrimaryDetail(apiLineId: String, id: Int, bypassCache: Boolean = false): Movie? {
        conflux?.takeIf { it.handles(apiLineId) }?.let { source ->
            return runCatching { source.detail(apiLineId, id) }.getOrNull()
        }
        val line = requireLine(apiLineId)
        val key = "detail:${line.cacheIdentity}:$id"
        val siteKey = "site:${line.cacheIdentity}"
        if (!bypassCache) {
            detailsCache.get(key, nowMs())?.let { return it }
            SiteCache.read(siteKey, key, Movie.serializer(), SiteCache.STALE_DETAIL_MS)?.let { hit ->
                detailsCache.put(key, hit.value, nowMs() + DETAIL_CACHE_TTL_MS)
                if (hit.isStale(nowMs(), SiteCache.STALE_DETAIL_MS)) {
                    refreshScope.launch {
                        runCatching { loadPrimaryDetail(apiLineId, id, bypassCache = true) }
                    }
                }
                return hit.value
            }
        }
        val detail = withFallback(line) { api ->
            api.getVod(action = "videolist", ids = id.toString())
                .list
                .firstOrNull()
                ?.toDomainOrNull(line)
        }
        detailsCache.put(key, detail, nowMs() + DETAIL_CACHE_TTL_MS)
        // 详情里带播放地址，只有真拿到片子才落盘，空结果不缓存，免得一直返空
        if (detail != null) SiteCache.write(siteKey, key, detail, Movie.serializer())
        return detail
    }

    /** 后台刷新分类：直接回源，写好内存 + 磁盘 + NAS 三份。 */
    private suspend fun refreshCategories(line: ApiLine, siteKey: String, key: String) {
        val categories = withFallback(line) { api ->
            api.getVod(action = "list").categories.mapNotNull { it.toDomainOrNull() }
        }
        if (categories.isEmpty()) return
        categoriesCache.put(key, categories, nowMs() + MOVIES_CACHE_TTL_MS)
        SiteCache.write(siteKey, key, categories, categoryListSerializer)
    }

    private fun prioritizedLines(primaryLineId: String, includeCoolingDown: Boolean = false): List<ApiLine> {
        // 搜索开关关掉的源不参与搜索（首页浏览照样能用它）
        val lines = apiLines.filter { it.searchEnabled }
        val primary = lines.firstOrNull { it.id == primaryLineId } ?: lines.firstOrNull() ?: return emptyList()
        // 用户自己扫码添加的源（custom_ 前缀）永远优先，避免排在几十个内置源后面被超时吃掉
        val customLines = lines
            .filter { it.id != primary.id && it.id.startsWith("custom_") }
            .filter { includeCoolingDown || !sourceHealth.isCoolingDown(it.id) }
            .sortedByDescending { sourceHealth.score(it.id) }
        return buildList {
            add(primary)
            addAll(customLines)
            addAll(
                lines
                    .filter {
                        it.id != primary.id &&
                            !it.id.startsWith("custom_") &&
                            (includeCoolingDown || !sourceHealth.isCoolingDown(it.id))
                    }
                    .sortedByDescending { sourceHealth.score(it.id) },
            )
        }
    }

    private fun mergeMovies(
        lines: List<ApiLine>,
        moviesByLine: Map<String, List<Movie>>,
        keyword: String? = null,
    ): List<Movie> {
        val priorityById = lines.mapIndexed { index, line -> line.id to index }.toMap()
        val wanted = keyword?.let { normalizeTitle(it) }.orEmpty()
        return moviesByLine
            .values
            .flatten()
            // 2026-12-20 排序先看「跟用户输入有多像」，同分才按源优先级：
            // 片名全等 > 以它开头 > 包含它 > 其它。之前只按源优先级排，
            // 结果里排第一的经常是一部片名里带这几个字的无关片子。
            .sortedWith(
                compareByDescending<Movie> { if (wanted.isBlank()) 0 else searchRelevance(it.name, wanted) }
                    .thenBy { priorityById[it.apiLineId] ?: Int.MAX_VALUE },
            )
            .distinctBy { "${normalizeTitle(it.name)}:${it.year.trim()}" }
    }

    /** 相关度：3 = 片名全等，2 = 片名以关键词开头，1 = 片名包含关键词，0 = 其它。 */
    private fun searchRelevance(name: String, normalizedKeyword: String): Int {
        val normalizedName = normalizeTitle(name)
        return when {
            normalizedName.isEmpty() -> 0
            normalizedName == normalizedKeyword -> 3
            normalizedName.startsWith(normalizedKeyword) -> 2
            normalizedName.contains(normalizedKeyword) -> 1
            else -> 0
        }
    }

    private companion object {
        // 搜索要让用户看到全部源的结果：并发拉高到 8 路，23 个源三轮内跑完；
        // 单个源给 6 秒，弱网电视也不至于立刻被判死。
        const val MAX_PARALLEL_SOURCE_REQUESTS = 8
        const val SEARCH_TIMEOUT_MS = 6_000L
        const val DETAIL_SOURCE_TIMEOUT_MS = 4_000L
        const val MOVIES_CACHE_TTL_MS = 5 * 60_000L
        const val DETAIL_CACHE_TTL_MS = 30 * 60_000L
    }
}

private val ApiLine.cacheIdentity: String
    get() = "$id:${baseUrls.joinToString(",")}"

/** 分类列表序列化器，给磁盘/NAS 缓存用 */
private val categoryListSerializer = ListSerializer(Category.serializer())

private fun Movie.isResumeMovie(movieName: String, expectedYear: String?): Boolean {
    val wanted = normalizeResumeTitle(movieName)
    val referenceYear = expectedYear.orEmpty().trim().take(4).toIntOrNull()
    val candidateYear = year.trim().take(4).toIntOrNull()
    return wanted.isNotEmpty() && normalizeResumeTitle(name) == wanted &&
        (referenceYear == null || candidateYear == null || referenceYear == candidateYear)
}

private fun Movie.withResumeSources(item: WatchHistoryItem): Movie? {
    val matches = playSources.filter { it.resumeEpisodeIndex(item) != null }
        .sortedWith(compareByDescending<PlaySource> { source ->
            source.episodes.any { it.url.isNotBlank() && it.url == item.episodeUrl }
        }.thenByDescending { source ->
            source.sourceName == item.sourceName || source.name == item.sourceName
        })
        .map { source ->
            source.copy(
                name = if (playSources.size == 1) apiLineName else "$apiLineName · ${source.sourceName}",
                lineId = apiLineId, lineName = apiLineName, movieId = id,
            )
        }
    return if (matches.isEmpty()) null else copy(playSources = matches)
}

private class TimedLruCache<T>(
    private val maxEntries: Int,
) {
    private val entries = object : LinkedHashMap<String, TimedCacheEntry<T>>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedCacheEntry<T>>): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    fun get(key: String, nowMs: Long): T? {
        val entry = entries[key] ?: return null
        if (entry.expiresAtMs > nowMs) return entry.value
        entries.remove(key)
        return null
    }

    @Synchronized
    fun put(key: String, value: T, expiresAtMs: Long) {
        entries[key] = TimedCacheEntry(value = value, expiresAtMs = expiresAtMs)
    }
}

private data class TimedCacheEntry<T>(
    val value: T,
    val expiresAtMs: Long,
)

private class SourceHealthTracker(
    private val nowMs: () -> Long,
) {
    private val stats = mutableMapOf<String, SourceHealthStats>()

    @Synchronized
    fun recordSuccess(lineId: String, latencyMs: Long) {
        val entry = stats.getOrPut(lineId, ::SourceHealthStats)
        entry.successes += 1
        entry.averageLatencyMs = if (entry.averageLatencyMs == 0L) {
            latencyMs
        } else {
            (entry.averageLatencyMs * 3 + latencyMs) / 4
        }
    }

    @Synchronized
    fun recordFailure(lineId: String) {
        val entry = stats.getOrPut(lineId, ::SourceHealthStats)
        entry.failures += 1
        entry.cooldownUntilMs = nowMs() + FAILURE_COOLDOWN_MS
    }

    @Synchronized
    fun isCoolingDown(lineId: String): Boolean {
        return stats[lineId]?.cooldownUntilMs?.let { it > nowMs() } == true
    }

    @Synchronized
    fun score(lineId: String): Long {
        val entry = stats[lineId] ?: return 0L
        return entry.successes * 1_000L - entry.failures * 500L - entry.averageLatencyMs / 10
    }

    private companion object {
        // 冷却从 2 分钟缩到 30 秒：源偶尔抖一下不该整整两分钟都不再搜它
        const val FAILURE_COOLDOWN_MS = 30_000L
    }
}

private data class SourceHealthStats(
    var successes: Long = 0,
    var failures: Long = 0,
    var averageLatencyMs: Long = 0,
    var cooldownUntilMs: Long = 0,
)
