package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import com.tvbox.app.data.CustomCovers
import com.tvbox.app.ui.theme.TvColors

/**
 * 背景剧照库。
 *
 * 首页那面墙用的所有照片都存在这里：第一格是「上传新图」，后面每一格是一张已存的背景，
 * 遥控器选中某张再按 OK 就把它删掉。首页按这里的前后顺序每 5 秒自动轮一张。
 */
@Composable
internal fun BackdropsScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val revision = CustomCovers.revision.intValue
    val images = remember(revision, state.homeBackdropRevision) {
        CustomCovers.homeBackdropFiles().mapNotNull { file ->
            runCatching {
                android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            }.getOrNull()
        }
    }
    val cursor = state.backdropCursor
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 52.dp, vertical = 22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "背景剧照库",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = if (state.backdropMoveMode)
                    "排序中：左右键挪这张图的位置（立即保存）· 按 OK 或返回结束排序"
                else "共 ${images.size} 张 · 每 10 秒自动轮一张 · 菜单键排序 · 选中已存的图按 OK 删除",
                color = if (state.backdropMoveMode) TvColors.Accent else TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                val focused = cursor == 0
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (focused) TvColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                        .then(
                            if (focused) Modifier.border(3.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                            else Modifier.border(2.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("＋", color = if (focused) TvColors.Accent else Color.White, style = MaterialTheme.typography.displaySmall)
                        Text(
                            text = "上传新背景图",
                            color = if (focused) TvColors.Accent else Color.White,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
            itemsIndexed(images) { index, image ->
                val focused = cursor == index + 1
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(10.dp))
                        .then(
                            if (focused) Modifier.border(3.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                            else Modifier,
                        ),
                ) {
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Text(
                        text = when {
                    focused && state.backdropMoveMode -> "◀▶ 排序中 · 第 ${index + 1} 张"
                    focused -> "▶ 第 ${index + 1} 张 · OK 删除"
                    else -> "第 ${index + 1} 张"
                },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Color(0x99000000))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
