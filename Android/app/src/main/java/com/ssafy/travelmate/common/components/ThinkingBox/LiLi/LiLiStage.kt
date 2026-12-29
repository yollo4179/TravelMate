package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import coil.compose.AsyncImage
import com.ssafy.travelmate.common.components.base.ChatStyle

/** LiLi를 자리에 꽉 차게 그린다. 자리가 낮아지면 아래쪽부터 가려져 얼굴은 남는다. */
@Composable
internal fun LiLiStage(imageFile: String, description: String, modifier: Modifier = Modifier, line: String = "") {
    Box(modifier.clipToBounds().testTag("lili_stage")) {
        Crossfade(imageFile, Modifier.fillMaxSize(), label = "lili_emotion") { shown ->
            AsyncImage(
                model = "file:///android_asset/lili/$shown",
                contentDescription = "LiLi · $description",
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (line.isNotEmpty()) {
            // 그림 아래쪽은 둥근 대화창이 살짝 덮으므로 그만큼 띄운다.
            Surface(
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(start = ChatStyle.padding, bottom = ChatStyle.panelRadius + ChatStyle.gap),
                color = Color.White.copy(alpha = 0.92f),
                contentColor = ChatStyle.ink,
                shape = RoundedCornerShape(ChatStyle.bubbleRadius)
            ) {
                Text(
                    line,
                    modifier = Modifier.padding(horizontal = ChatStyle.padding, vertical = ChatStyle.small),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Preview
@Composable
private fun StagePreview() {
    LiLiStage("happy_smile.png", "웃는 얼굴", line = "듣고 있어요!")
}
