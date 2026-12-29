package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.R
import com.ssafy.travelmate.common.components.base.BaseRoundButton
import com.ssafy.travelmate.common.components.base.ChatStyle

@Composable
internal fun LiLiHeader(
    status: String,
    reading: Boolean,
    readingDescription: String,
    settingsEnabled: Boolean,
    onBack: () -> Unit,
    onReading: () -> Unit,
    onSettings: () -> Unit
) {
    Surface(color = ChatStyle.header, contentColor = ChatStyle.ink) {
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(ChatStyle.small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BaseRoundButton(
                icon = Icons.Default.ArrowBack,
                description = "처음 화면으로",
                onClick = onBack,
                modifier = Modifier.testTag("conversation_back")
            )
            LiLiFace(42.dp)
            Column(Modifier.weight(1f).padding(horizontal = ChatStyle.gap)) {
                Text("여행 메이트", style = MaterialTheme.typography.titleMedium)
                Text(status, style = MaterialTheme.typography.bodySmall, color = ChatStyle.muted, maxLines = 1)
            }
            BaseRoundButton(
                icon = ImageVector.vectorResource(if (reading) R.drawable.ic_volume_on else R.drawable.ic_volume_off),
                description = readingDescription,
                onClick = onReading,
                modifier = Modifier.testTag("voice_reading"),
                tint = if (reading) ChatStyle.blue else ChatStyle.ink
            )
            BaseRoundButton(
                icon = Icons.Default.MoreVert,
                description = "검색 설정",
                onClick = onSettings,
                modifier = Modifier.testTag("conversation_settings"),
                enabled = settingsEnabled
            )
        }
    }
}

@Preview
@Composable
private fun HeaderPreview() {
    LiLiHeader("LiLi", false, "읽기 켜기", true, {}, {}, {})
}
