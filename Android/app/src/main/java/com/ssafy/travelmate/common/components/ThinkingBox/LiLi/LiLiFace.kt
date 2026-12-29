package com.ssafy.travelmate.common.components.ThinkingBox.LiLi

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ssafy.travelmate.R

@Composable
internal fun LiLiFace(size: Dp) {
    Image(painterResource(R.drawable.lili_face), null, Modifier.size(size).clip(CircleShape))
}

@Preview
@Composable
private fun FacePreview() {
    LiLiFace(42.dp)
}
