package com.ssafy.travelmate.common.components.ThinkingBox.base

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.common.components.base.ChatStyle

/** 말풍선은 글 길이만큼만 넓어지고, 말한 쪽의 반대편에 빈자리를 남긴다. */
@Composable
internal fun BaseBubble(
    text: String,
    tag: String,
    background: Color,
    foreground: Color,
    side: Alignment.Horizontal,
    face: @Composable () -> Unit = {},
    below: @Composable () -> Unit = {}
) {
    val room = if (side == Alignment.End) PaddingValues(start = 48.dp) else PaddingValues(end = 32.dp)
    Row(
        modifier = Modifier.fillMaxWidth().padding(room),
        horizontalArrangement = Arrangement.spacedBy(ChatStyle.small, side)
    ) {
        face()
        Surface(
            modifier = Modifier.weight(1f, fill = false).widthIn(max = 480.dp).testTag(tag),
            color = background,
            contentColor = foreground,
            shape = RoundedCornerShape(ChatStyle.bubbleRadius)
        ) {
            Column(Modifier.padding(horizontal = ChatStyle.padding, vertical = ChatStyle.gap)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                below()
            }
        }
    }
}

@Preview
@Composable
private fun BubblePreview() {
    BaseBubble("안녕", "example", Color.White, ChatStyle.ink, Alignment.Start)
}
