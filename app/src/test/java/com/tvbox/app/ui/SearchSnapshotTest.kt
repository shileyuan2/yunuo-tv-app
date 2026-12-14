package com.tvbox.app.ui

import android.graphics.Bitmap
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
 * 搜索页快照：跑的是 App 里同一个 SearchScreen（三栏：历史 / 键盘 / 热门）。
 * Robolectric 里 Coil 不出图，这里只验证版式与选中态。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class SearchSnapshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun movie(id: Int, name: String, type: String) = Movie(
        id = id,
        apiLineId = "liangzi",
        apiLineName = "量子",
        name = name,
        typeId = 1,
        typeName = type,
        posterUrl = "",
        remarks = "全24集",
        year = "2026",
        area = "大陆",
        language = "国语",
        actor = "",
        director = "",
        duration = "",
        description = "",
        playSources = emptyList(),
    )

    @Test
    fun snapshotSearch() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.tvbox.app.data.CustomCovers.init(app)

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
            movie(1, "繁花", "剧情 年代"),
            movie(2, "风起陇西", "古装 悬疑"),
            movie(3, "飞驰人生", "喜剧"),
            movie(4, "父母爱情", "家庭"),
            movie(5, "狂飙", "犯罪"),
            movie(6, "三体", "科幻"),
        )
        stateFlow.value = stateFlow.value.copy(
            screen = TvScreen.Search,
            movies = movies,
            // 输入 f：右栏实时变成 f 开头的片名，越打越精准
            searchQuery = "f",
            searchHistory = listOf("繁花", "狂飙", "三体", "人世间", "县委大院", "长相思"),
            searchZone = 1,
            searchKeyRow = 1,
            searchKeyCol = 5,
            searchShowResults = false,
        )

        composeRule.setContent {
            TVBoxTheme {
                SearchScreen(state = stateFlow.value, actions = viewModel)
            }
        }
        composeRule.waitForIdle()
        repeat(3) {
            Thread.sleep(600)
            composeRule.waitForIdle()
        }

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
        composeRule.runOnUiThread { decor.draw(android.graphics.Canvas(bitmap)) }
        val out = File("/home/user/Doubao/chats/38455013815470338/ui_snapshot_search.png")
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SNAPSHOT_SAVED=${out.absolutePath} ${bitmap.width}x${bitmap.height}")
    }
}
