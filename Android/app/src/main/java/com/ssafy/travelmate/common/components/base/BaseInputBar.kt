package com.ssafy.travelmate.common.components.base

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/** [notice]는 늘 보이고, [options]는 글을 쓰는 동안 대화에 자리를 내주려고 숨긴다. */
@Composable
internal fun BaseInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    hint: String,
    focus: FocusRequester,
    notice: @Composable ColumnScope.() -> Unit = {},
    options: @Composable ColumnScope.() -> Unit = {},
    trailing: @Composable () -> Unit = {}
) {
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime
    val typing by remember(density, keyboard) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    Surface(color = Color.White.copy(alpha = 0.95f), contentColor = ChatStyle.ink) {
        Column(Modifier.fillMaxWidth().padding(horizontal = ChatStyle.inset, vertical = ChatStyle.small)) {
            notice()
            if (!typing) {
                Column(Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState()), content = options)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ChatStyle.small)
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = trailing,
                    maxLines = 3,
                    modifier = Modifier.weight(1f).focusRequester(focus).testTag("conversation_input"),
                    shape = RoundedCornerShape(ChatStyle.inputRadius),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = ChatStyle.ink,
                        unfocusedTextColor = ChatStyle.ink,
                        disabledTextColor = ChatStyle.muted,
                        focusedBorderColor = ChatStyle.blue,
                        unfocusedBorderColor = ChatStyle.handle,
                        focusedPlaceholderColor = ChatStyle.muted,
                        unfocusedPlaceholderColor = ChatStyle.muted
                    )
                )
                BaseRoundButton(
                    icon = Icons.Default.Send,
                    description = when {
                        !enabled -> "메시지 전송, 답변 대기 중"
                        value.isBlank() -> "메시지 전송, 입력 필요"
                        else -> "메시지 전송, 전송 가능"
                    },
                    onClick = onSend,
                    modifier = Modifier.testTag("conversation_send"),
                    size = 48.dp,
                    background = ChatStyle.blue,
                    tint = Color.White,
                    enabled = enabled && value.isNotBlank()
                )
            }
        }
    }
}

@Preview
@Composable
private fun InputPreview() {
    BaseInputBar("안녕", {}, {}, true, "입력", remember { FocusRequester() })
}
