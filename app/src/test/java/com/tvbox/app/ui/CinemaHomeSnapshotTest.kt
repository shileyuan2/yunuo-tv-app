package com.tvbox.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.tvbox.app.domain.Movie
import com.tvbox.app.ui.theme.TVBoxTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 没有模拟器也要看到真实界面：用 Robolectric 把 Compose 真正光栅化成 PNG。
 * 这不是重画的示意图，跑的就是 App 里的同一个 CinemaHome。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-xhdpi")
class CinemaHomeSnapshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val names = listOf(
        "古乐风华录", "文成传奇", "宝珠", "多喜一家人", "十万狂花入梦来", "第五名发家",
        "长相思", "繁花", "三体", "狂飙", "人世间", "县委大院",
    )

    private fun poster(index: Int): String {
        val f = File("/tmp/posters/p$index.jpg")
        return if (f.exists()) "file://" + f.absolutePath else ""
    }

    private fun movie(id: Int, name: String, type: String, year: String, remarks: String, posterIndex: Int = 0) = Movie(
        id = id,
        apiLineId = "liangzi",
        apiLineName = "量子",
        name = name,
        typeId = 1,
        typeName = type,
        posterUrl = poster(posterIndex),
        remarks = remarks,
        year = year,
        area = "大陆",
        language = "国语",
        actor = "",
        director = "",
        duration = "",
        description = "$name 的剧情简介，用来确认正文两行截断后的排版效果。",
        playSources = emptyList(),
    )

    @Test
    fun snapshotCinemaHome() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.tvbox.app.data.CustomCovers.init(app)
        // 把真实海报写进自定义封面库，走的是用户点「换背景图」时同一条链路
        for (i in 0..5) {
            val f = File("/tmp/posters/p$i.jpg")
            if (f.exists()) {
                com.tvbox.app.data.CustomCovers.save(names[i], f.readBytes())
            }
        }

        // preload：Robolectric 里 Coil 不会自己跑，先把图解码进内存缓存
        runCatching {
            val loader = coil.Coil.imageLoader(app)
            kotlinx.coroutines.runBlocking {
                for (i in 0..5) {
                    val f = File("/tmp/posters/p$i.jpg")
                    if (f.exists()) {
                        loader.execute(
                            coil.request.ImageRequest.Builder(app)
                                .data(f)
                                .size(480, 720)
                                .build()
                        )
                    }
                }
            }
        }

        val viewModel = TvBoxViewModel(
            historyRepository = object : com.tvbox.app.data.HistoryRepository {
                override suspend fun getHistory() = emptyList<com.tvbox.app.domain.WatchHistoryItem>()
                override suspend fun saveProgress(item: com.tvbox.app.domain.WatchHistoryItem) =
                    emptyList<com.tvbox.app.domain.WatchHistoryItem>()
                override suspend fun clearHistory() = emptyList<com.tvbox.app.domain.WatchHistoryItem>()
            },
            platformLiveFavoritesRepository = object : com.tvbox.app.data.PlatformLiveFavoritesRepository {
                override suspend fun getFavorites() = emptyList<com.tvbox.app.domain.PlatformLiveRoom>()
                override suspend fun toggleFavorite(room: com.tvbox.app.domain.PlatformLiveRoom) =
                    emptyList<com.tvbox.app.domain.PlatformLiveRoom>()
            },
        )
        val stateField = TvBoxViewModel::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = stateField.get(viewModel) as MutableStateFlow<TvBoxUiState>

        val movies = listOf(
            movie(1, "古乐风华录", "剧情 古装", "2026", "全26集", 3),
            movie(2, "文成传奇", "都市", "2026", "更新至12集", 0),
            movie(3, "宝珠", "古装", "2026", "预告", 1),
            movie(4, "多喜一家人", "家庭", "2025", "全40集", 2),
            movie(5, "十万狂花入梦来", "古装", "2026", "更新至8集", 4),
            movie(6, "第五名发家", "纪实", "2026", "全6集", 5),
            movie(7, "长相思", "古装", "2025", "全39集", 1),
            movie(8, "繁花", "年代", "2025", "全30集", 2),
            movie(9, "三体", "科幻", "2025", "全30集", 3),
            movie(10, "狂飙", "刑侦", "2025", "全39集", 0),
            movie(11, "人世间", "家庭", "2024", "全58集", 4),
            movie(12, "县委大院", "现实", "2024", "全24集", 5),
        )
        stateFlow.value = stateFlow.value.copy(
            movies = movies,
            homeLoading = false,
            homeError = null,
            homeDiag = "",
            homeNavCursor = HOME_CARD_BASE + 1,
        )

        composeRule.setContent {
            TVBoxTheme {
                CinemaHome(state = stateFlow.value, actions = viewModel)
            }
        }
        composeRule.waitForIdle()
        repeat(6) {
            Thread.sleep(900)
            composeRule.waitForIdle()
        }

        // captureToImage 依赖 PixelCopy，Robolectric 里没有，改成直接把窗口画到软件 Bitmap
        val activity = composeRule.activity
        composeRule.runOnUiThread { activity.window.decorView.requestLayout() }
        composeRule.waitForIdle()
        val decor = activity.window.decorView
        decor.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1920, 1080)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        composeRule.runOnUiThread {
            decor.draw(android.graphics.Canvas(bitmap))
        }
        val out = File("/home/user/Doubao/chats/38455013815470338/ui_snapshot_home.png")
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SNAPSHOT_SAVED=${out.absolutePath} ${bitmap.width}x${bitmap.height}")
    }
}
