package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.common.components.ThinkingBox.base.BaseBubble
import com.ssafy.travelmate.common.components.base.ChatStyle

@Composable
internal fun LiLiBubble(text: String, tag: String, evidence: @Composable () -> Unit = {}) {
    BaseBubble(
        text = text,
        tag = tag,
        background = ChatStyle.blush,
        foreground = ChatStyle.ink,
        side = Alignment.Start,
        face = { LiLiFace(34.dp) },
        below = evidence
    )
}

@Preview
@Composable
private fun LiLiPreview() {
    LiLiBubble("산책길을 찾아볼게요.", "message_1")
}
