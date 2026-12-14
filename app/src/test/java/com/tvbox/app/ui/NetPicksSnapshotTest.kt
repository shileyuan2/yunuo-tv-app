package com.tvbox.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.tvbox.app.domain.DoubanHotItem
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
 * 「全网推荐」页快照：三个榜 tab + 6 列海报墙。
 * Robolectric 里 Coil 出不了网络图，海报位是空块，这里只验证版式与选中态。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class NetPicksSnapshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun snapshotNetPicks() {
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

        val names = listOf(
            "可能的爱" to 8.6, "两京十五日" to 8.1, "疯狂动物城2" to 8.9,
            "繁花" to 8.7, "风起陇西" to 8.4, "父辈的荣耀" to 8.2,
            "漫长的季节" to 9.4, "yes 我是" to 7.9, "沙丘2" to 8.3,
            "哪吒之魔童闹海" to 8.5, "三体" to 8.8, "狂飙" to 8.5,
        )
        val items = names.mapIndexed { index, (name, score) ->
            DoubanHotItem(
                doubanId = "d$index",
                title = name,
                posterUrl = "",
                score = score,
                ratingCount = 10000,
                subtitle = "2026 / 中国大陆 / 剧情",
            )
        }
        stateFlow.value = stateFlow.value.copy(
            screen = TvScreen.NetPicks,
            netPicksTab = 0,
            netPicksItems = items,
            netPicksCursor = 4,
            netPicksZone = 2,
        )

        composeRule.setContent {
            TVBoxTheme {
                NetPicksScreen(state = stateFlow.value, actions = viewModel)
            }
        }
        composeRule.waitForIdle()
        repeat(2) {
            Thread.sleep(400)
            composeRule.waitForIdle()
        }

        val activity = composeRule.activity
        val decor = activity.window.decorView
        decor.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1920, 1080)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        composeRule.runOnUiThread { decor.draw(android.graphics.Canvas(bitmap)) }
        val out = File("/home/user/Doubao/chats/38455013815470338/ui_snapshot_netpicks.png")
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SNAPSHOT_SAVED=${out.absolutePath}")
    }
}
