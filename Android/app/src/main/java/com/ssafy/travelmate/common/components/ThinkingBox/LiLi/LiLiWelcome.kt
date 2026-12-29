package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.R
import com.ssafy.travelmate.common.components.base.BaseNamedButton
import com.ssafy.travelmate.common.components.base.ChatStyle

/** 대화를 시작하기 전 화면. 글로 할지 말로 할지 그림을 눌러 고른다. */
@Composable
internal fun LiLiWelcome(
    imageFile: String,
    description: String,
    line: String,
    voiceEnabled: Boolean,
    voiceDescription: String,
    onKeyboard: () -> Unit,
    onVoice: () -> Unit
) {
    Box(Modifier.fillMaxSize().testTag("lili_welcome")) {
        LiLiStage(imageFile, description, Modifier.fillMaxSize().padding(top = 72.dp))
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.55f)
                .background(Brush.verticalGradient(listOf(ChatStyle.night.copy(alpha = 0f), ChatStyle.night.copy(alpha = 0.92f))))
        )
        Text(
            "여행 메이트",
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(ChatStyle.small),
            style = MaterialTheme.typography.titleMedium.copy(
                color = Color.White,
                shadow = Shadow(ChatStyle.night, blurRadius = 12f)
            )
        )
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(ChatStyle.panelRadius),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            Surface(
                modifier = Modifier.testTag("welcome_line").semantics { liveRegion = LiveRegionMode.Polite },
                color = Color.White.copy(alpha = 0.94f),
                contentColor = ChatStyle.ink,
                shape = RoundedCornerShape(ChatStyle.panelRadius)
            ) {
                Text(
                    line,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = ChatStyle.inset),
                    textAlign = TextAlign.Center
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                BaseNamedButton(
                    icon = ImageVector.vectorResource(R.drawable.ic_keyboard),
                    name = "키보드",
                    description = "키보드로 대화하기",
                    onClick = onKeyboard,
                    tag = "welcome_keyboard",
                    size = 76.dp,
                    background = Color.White.copy(alpha = 0.24f),
                    tint = Color.White,
                    nameColor = Color.White
                )
                BaseNamedButton(
                    icon = ImageVector.vectorResource(R.drawable.ic_mic),
                    name = "음성",
                    description = voiceDescription,
                    onClick = onVoice,
                    tag = "welcome_voice",
                    size = 76.dp,
                    background = ChatStyle.rose,
                    tint = Color.White,
                    nameColor = Color.White,
                    enabled = voiceEnabled
                )
            }
        }
    }
}

@Preview
@Composable
private fun WelcomePreview() {
    LiLiWelcome("excited_lead.png", "손을 뻗은 모습", "어디로 떠나볼까요?", true, "말하기", {}, {})
}
