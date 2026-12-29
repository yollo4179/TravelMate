package com.ssafy.travelmate.conversation

import android.content.ActivityNotFoundException
import android.content.Intent as AndroidIntent
import android.net.Uri
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable
internal fun PlaceStrip(
    places: List<Place>,
    notes: List<PlaceNote>?,
    state: ConversationState,
    viewModel: ConversationViewModel
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(places, key = { it.placeId }) { place ->
            val lines = notes.linesFor(place.placeId)
            val texts = remember(place, lines) { placeTexts(place.description, lines) }
            PlaceCard(place, texts, state, viewModel)
        }
    }
}

@Composable
private fun PlaceCard(
    place: Place,
    texts: PlaceTexts,
    state: ConversationState,
    viewModel: ConversationViewModel
) {
    val key = "place_${place.placeId}"
    val selected = state.selected?.placeId == place.placeId
    val distance = placeDistance(place, state.reply?.location, state.here)
    OutlinedCard(
        modifier = Modifier.width(248.dp).testTag(key),
        colors = CardDefaults.outlinedCardColors(containerColor = Color.White)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            place.imageUrl?.takeIf { isWebUrl(it) }?.let {
                AsyncImage(
                    model = it,
                    contentDescription = place.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(114.dp).clip(RoundedCornerShape(10.dp))
                )
            }
            Text(place.name, style = MaterialTheme.typography.titleMedium)
            Text(areaLabel(place.region, place.city), style = MaterialTheme.typography.bodySmall)
            if (distance.isNotEmpty()) Text(distance, color = Color(0xff176ec1))
            place.walkableFact?.let { Text(it, color = Color(0xff1f6b4a)) }
            place.closingNotice?.let { Text(it, color = Color(0xffa4541c)) }
            place.visitCondition?.let { condition ->
                Text(condition.type?.label.orEmpty(), color = Color(0xff8a5a00))
                ExternalLink("출처: ${condition.source}", condition.sourceUrl, "${key}_source")
                condition.quote?.let { Text(plainText(it), style = MaterialTheme.typography.bodySmall) }
            }
            FilterChip(
                selected = selected,
                onClick = { viewModel.select(place) },
                modifier = Modifier.testTag("${key}_pick"),
                label = { Text(if (selected) "기준으로 고름" else "여기를 기준으로") }
            )
            if (place.position() != null) {
                OutlinedButton(
                    onClick = { viewModel.showRoute(place) },
                    enabled = !state.busy,
                    modifier = Modifier.testTag("${key}_route")
                ) { Text("경로 보기") }
            }
            texts.lines.forEachIndexed { index, line ->
                val color = when (line.kind) {
                    "CONFIRMED" -> Color(0xff1f6b4a)
                    "CAUTION" -> Color(0xffa4541c)
                    "UNCERTAIN", "UNVERIFIED" -> Color(0xff536878)
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Text(line.text, color = color, style = MaterialTheme.typography.bodyMedium)
                Quotes("원문", line.citations, "${key}_note_$index", state, viewModel)
            }
            if (texts.introduction.isNotEmpty()) {
                val introKey = "${key}_intro"
                val expanded = introKey in state.expanded
                val cut = introKey in state.clipped
                Text(
                    text = texts.introduction,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) viewModel.setClipped(introKey, it.hasVisualOverflow) }
                )
                if (cut || expanded) {
                    TextButton(
                        onClick = { viewModel.toggleExpanded(introKey) },
                        modifier = Modifier.testTag(introKey)
                    ) { Text(if (expanded) "접기" else "더 보기") }
                }
            }
        }
    }
}

@Composable
internal fun Quotes(
    label: String,
    citations: List<Citation>,
    key: String,
    state: ConversationState,
    viewModel: ConversationViewModel
) {
    if (citations.isEmpty()) return
    val tag = "${key}_quotes"
    TextButton(
        onClick = { viewModel.toggleExpanded(tag) },
        modifier = Modifier.testTag(tag)
    ) { Text("$label ${citations.size}개") }
    if (tag in state.expanded) {
        citations.forEach {
            Text(
                plainText(it.quote),
                modifier = Modifier.padding(start = 10.dp, bottom = 6.dp),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun isWebUrl(url: String): Boolean {
    val uri = Uri.parse(url)
    return uri.scheme.orEmpty().lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}

@Composable
internal fun ExternalLink(label: String, url: String?, tag: String) {
    if (url == null || !isWebUrl(url)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        return
    }
    val context = LocalContext.current
    TextButton(
        modifier = Modifier.testTag(tag),
        onClick = {
            try {
                context.startActivity(AndroidIntent(AndroidIntent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                android.widget.Toast.makeText(context, "링크를 열 수 없습니다.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    ) { Text(label) }
}
