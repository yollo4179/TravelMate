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
internal fun LiLiThinkingBox(progress: String, onCancel: () -> Unit) {
    LiLiBubble(progress, "conversation_progress") {
        TextButton(onClick = onCancel, modifier = Modifier.testTag("conversation_cancel")) { Text("취소") }
    }
}

@Preview
@Composable
private fun ThinkingPreview() {
    LiLiThinkingBox("찾아보고 있어요…") {}
}
