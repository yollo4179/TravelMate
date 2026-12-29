package com.ssafy.travelmate.common.components.ThinkingBox.me

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import com.ssafy.travelmate.common.components.ThinkingBox.base.BaseBubble
import com.ssafy.travelmate.common.components.base.ChatStyle

@Composable
internal fun MyBubble(text: String, tag: String) {
    BaseBubble(text, tag, ChatStyle.blue, Color.White, Alignment.End)
}

@Preview
@Composable
private fun MyPreview() {
    MyBubble("숲을 걷고 싶어", "message_0")
}
