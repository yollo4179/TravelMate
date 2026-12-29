package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.R
import com.ssafy.travelmate.common.components.base.*

/** 말을 듣는 동안 대화창 자리에 놓는 화면 */
@Composable
internal fun LiLiListening(
    spoken: String,
    onKeyboard: () -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val microphone = ImageVector.vectorResource(R.drawable.ic_mic)
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ChatStyle.gap)
    ) {
        Surface(color = Color.White, contentColor = ChatStyle.ink, shape = RoundedCornerShape(ChatStyle.bubbleRadius)) {
            Row(
                modifier = Modifier.padding(horizontal = ChatStyle.inset, vertical = ChatStyle.small),
                horizontalArrangement = Arrangement.spacedBy(ChatStyle.small),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(microphone, null, Modifier.size(16.dp), ChatStyle.blue)
                Text("음성 인식 중…", style = MaterialTheme.typography.labelLarge)
                BaseSoundBars(ChatStyle.violet)
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ChatStyle.padding),
            color = Color.White.copy(alpha = 0.7f),
            contentColor = ChatStyle.ink,
            shape = RoundedCornerShape(ChatStyle.bubbleRadius)
        ) {
            Column(
                modifier = Modifier.padding(ChatStyle.padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ChatStyle.small)
            ) {
                Text(
                    if (spoken.isBlank()) "편하게 말씀해 주세요" else "“$spoken”",
                    modifier = Modifier.testTag("voice_partial"),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Text(
                    "말씀을 마치면 완료를 누르거나 잠시 기다려 주세요.",
                    color = ChatStyle.muted,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        }
        BaseSoundWave(Modifier.fillMaxWidth().height(68.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BaseNamedButton(
                icon = ImageVector.vectorResource(R.drawable.ic_keyboard),
                name = "키보드",
                description = "키보드로 이어서 쓰기",
                onClick = onKeyboard,
                tag = "voice_keyboard",
                size = 48.dp,
                background = ChatStyle.cloud,
                tint = ChatStyle.muted,
                nameColor = ChatStyle.muted
            )
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(ChatStyle.blue.copy(alpha = 0.10f), size.minDimension / 2)
                    drawCircle(ChatStyle.blue.copy(alpha = 0.16f), size.minDimension * 0.42f)
                }
                BaseRoundButton(
                    icon = microphone,
                    description = "마이크, 듣는 중, 음성 입력 마치기",
                    onClick = onFinish,
                    modifier = Modifier.testTag("voice_microphone"),
                    size = 68.dp,
                    background = ChatStyle.blue,
                    tint = Color.White
                )
            }
            BaseNamedButton(
                icon = Icons.Default.Check,
                name = "완료",
                description = "말하기 완료",
                onClick = onFinish,
                tag = "voice_finish",
                size = 48.dp,
                background = ChatStyle.blue,
                tint = Color.White,
                nameColor = ChatStyle.blue
            )
        }
        TextButton(onClick = onCancel, modifier = Modifier.testTag("voice_cancel")) { Text("취소", color = ChatStyle.muted) }
    }
}

@Preview
@Composable
private fun ListeningPreview() {
    LiLiListening("종묘 근처에 조용한 산책길 있어?", {}, {}, {})
}
