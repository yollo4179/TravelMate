package com.ssafy.travelmate.common.components.base

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun BaseRoundButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    background: Color = Color.Transparent,
    tint: Color = ChatStyle.ink,
    enabled: Boolean = true
) {
    Box(
        modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, description, Modifier.size(size / 2), tint) }
}

/** 둥근 그림 단추 아래에 이름을 단다. */
@Composable
internal fun BaseNamedButton(
    icon: ImageVector,
    name: String,
    description: String,
    onClick: () -> Unit,
    tag: String,
    size: Dp,
    background: Color,
    tint: Color,
    nameColor: Color,
    enabled: Boolean = true
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BaseRoundButton(icon, description, onClick, Modifier.testTag(tag), size, background, tint, enabled)
        Text(
            name,
            modifier = Modifier.padding(top = ChatStyle.small),
            color = nameColor,
            style = MaterialTheme.typography.labelLarge
        )
    }
}

@Preview
@Composable
private fun RoundButtonPreview() {
    BaseNamedButton(Icons.Default.Close, "닫기", "닫기", {}, "close", 56.dp, ChatStyle.rose, Color.White, ChatStyle.ink)
}
