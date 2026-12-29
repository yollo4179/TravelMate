package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.common.components.base.ChatStyle

@Composable
internal fun LiLiStreamingBubble(text: String) {
    LiLiBubble(text + "▍", "streaming")
}

@Preview
@Composable
private fun StreamingPreview() {
    LiLiStreamingBubble("여기는")
}
