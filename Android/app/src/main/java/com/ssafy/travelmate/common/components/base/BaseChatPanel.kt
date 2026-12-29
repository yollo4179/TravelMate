package com.ssafy.travelmate.common.components.base

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

private const val FIRST_SHARE = 0.3f
private const val SMALLEST_SHARE = 0.05f
private const val LARGEST_SHARE = 0.6f

/**
 * 위에는 그림, 아래에는 대화가 있는 화면. 손잡이를 끌면 둘의 비율이 바뀐다.
 * 키보드가 올라오면 입력창만 따라 올라가고 그림과 대화창의 윗선은 그대로 있다.
 */
@Composable
internal fun BaseChatPanel(
    header: @Composable () -> Unit,
    scene: @Composable (Modifier) -> Unit,
    messages: @Composable (Modifier) -> Unit,
    input: @Composable () -> Unit
) {
    var share by rememberSaveable { mutableFloatStateOf(FIRST_SHARE) }
    Column(Modifier.fillMaxSize()) {
        header()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val room = constraints.maxHeight.toFloat()
            val top = maxHeight * share
            scene(Modifier.fillMaxWidth().height(top + ChatStyle.panelRadius))
            // 높이는 키보드와 상관없이 정하고, 키보드에 가려지는 만큼은 아래쪽에서만 뺀다.
            Column(Modifier.padding(top = top).fillMaxSize().imePadding()) {
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = RoundedCornerShape(topStart = ChatStyle.panelRadius, topEnd = ChatStyle.panelRadius),
                    color = ChatStyle.paper,
                    contentColor = ChatStyle.ink
                ) {
                    Column {
                        val dragging = rememberDraggableState { moved ->
                            if (room > 0) share = (share + moved / room).coerceIn(SMALLEST_SHARE, LARGEST_SHARE)
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .draggable(dragging, Orientation.Vertical)
                                .testTag("chat_handle"),
                            contentAlignment = Alignment.Center
                        ) { Box(Modifier.size(width = 40.dp, height = 4.dp).background(ChatStyle.handle, CircleShape)) }
                        messages(Modifier.weight(1f).fillMaxWidth())
                    }
                }
                input()
            }
        }
    }
}

@Preview
@Composable
private fun PanelPreview() {
    BaseChatPanel({ Text("여행 메이트") }, { Text("LiLi", it) }, { Text("안녕!", it) }, { Text("입력") })
}
