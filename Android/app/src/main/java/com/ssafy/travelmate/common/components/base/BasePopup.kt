package com.ssafy.travelmate.common.components.base

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.Dialog

@Composable
internal fun BasePopup(
    tag: String,
    onClose: () -> Unit,
    picture: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onClose) {
        Surface(
            modifier = Modifier.fillMaxWidth().testTag(tag),
            shape = RoundedCornerShape(ChatStyle.panelRadius),
            color = Color.White,
            contentColor = ChatStyle.ink
        ) {
            Box {
                Column {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        picture()
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(ChatStyle.padding),
                            verticalArrangement = Arrangement.spacedBy(ChatStyle.small),
                            content = content
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(ChatStyle.padding),
                        horizontalArrangement = Arrangement.spacedBy(ChatStyle.gap),
                        content = actions
                    )
                }
                BaseRoundButton(
                    icon = Icons.Default.Close,
                    description = "닫기",
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.TopEnd).padding(ChatStyle.small).testTag("${tag}_close"),
                    background = ChatStyle.night.copy(alpha = 0.5f),
                    tint = Color.White
                )
            }
        }
    }
}

@Preview
@Composable
private fun PopupPreview() {
    BasePopup("example", {}) { Text("종묘") }
}
