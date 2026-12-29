package com.ssafy.travelmate.common.components.base

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.common.components.base.ChatStyle
import androidx.compose.foundation.shape.RoundedCornerShape

internal enum class TagColor { PRIMARY, NEUTRAL }

@Composable
internal fun BaseTag(
    text: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    color: TagColor = TagColor.PRIMARY,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val palette = MaterialTheme.colorScheme
    val accent = when (color) {
        TagColor.PRIMARY -> palette.primaryContainer
        TagColor.NEUTRAL -> palette.secondaryContainer
    }
    val shape = RoundedCornerShape(ChatStyle.gap)
    if (onClick == null) {
        Surface(modifier, shape = shape, color = if (selected) accent else palette.surfaceVariant) {
            Text(text, Modifier.padding(ChatStyle.small), style = MaterialTheme.typography.labelLarge)
        }
        return
    }
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = shape,
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent),
        label = { Text(text) }
    )
}

@Preview
@Composable
private fun TagPreview() {
    BaseTag("추천", selected = true) {}
}
