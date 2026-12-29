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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.sp
import com.ssafy.travelmate.R

internal data class BottomItem(val label: String, val icon: ImageVector, val tag: String)

@Composable
internal fun BaseBottomBar(items: List<BottomItem>, selected: String?, onSelect: (BottomItem) -> Unit) {
    NavigationBar {
        items.forEach { item ->
            NavigationBarItem(
                modifier = Modifier.testTag(item.tag),
                selected = item.tag == selected,
                icon = { Icon(item.icon, item.label, Modifier.size(30.dp)) },
                label = { Text(item.label, fontSize = 12.sp, maxLines = 1) },
                onClick = { onSelect(item) }
            )
        }
    }
}

@Preview
@Composable
private fun BottomBarPreview() {
    BaseBottomBar(listOf(BottomItem("대화", ImageVector.vectorResource(R.drawable.ic_chat), "chat")), "chat") {}
}
