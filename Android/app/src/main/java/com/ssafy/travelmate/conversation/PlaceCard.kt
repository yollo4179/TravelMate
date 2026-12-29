package com.ssafy.travelmate.conversation

import android.content.ActivityNotFoundException
import android.content.Intent as AndroidIntent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.ssafy.travelmate.common.components.base.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

internal data class PlaceActions(
    val onSelect: (Place) -> Unit,
    val onRoute: (Place) -> Unit,
    val onExpand: (String) -> Unit,
    val onOpen: (Place) -> Unit
)

@Composable
internal fun PlaceStrip(
    places: List<Place>,
    notes: List<PlaceNote>?,
    state: ConversationState,
    actions: PlaceActions
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(ChatStyle.gap)
    ) {
        items(places, key = { it.placeId }) { place ->
            val lines = notes.linesFor(place.placeId)
            PlaceCard(place, remember(place, lines) { cardLines(placeTexts(place.description, lines).lines) }, state, actions)
        }
    }
}

/** 카드에는 첫 줄과, 조심하거나 확실하지 않다는 줄 하나만 싣는다. 나머지는 자세히 보기에 있다. */
internal fun cardLines(lines: List<NoteLine>): List<NoteLine> =
    listOfNotNull(
        lines.firstOrNull(),
        lines.drop(1).firstOrNull { it.kind in setOf("CAUTION", "UNCERTAIN", "UNVERIFIED") }
    )

internal fun lineColor(kind: String): Color = when (kind) {
    "CONFIRMED" -> ChatStyle.green
    "CAUTION" -> ChatStyle.caution
    "UNCERTAIN", "UNVERIFIED" -> ChatStyle.muted
    else -> ChatStyle.ink
}

@Composable
private fun PlaceCard(place: Place, lines: List<NoteLine>, state: ConversationState, actions: PlaceActions) {
    val small = MaterialTheme.typography.bodySmall
    val distance = placeDistance(place, state.reply?.location, state.here)
    val where = listOf(districtLabel(place.city), distance).filter { it.isNotEmpty() }.joinToString(" · ")
    Column(
        modifier = Modifier
            .width(184.dp)
            .clip(RoundedCornerShape(ChatStyle.bubbleRadius))
            .background(Color.White)
            .clickable(onClickLabel = "자세히 보기", role = Role.Button) { actions.onOpen(place) }
            .testTag("place_${place.placeId}")
            .padding(ChatStyle.gap),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        place.imageUrl?.takeIf { isWebUrl(it) }?.let {
            AsyncImage(
                model = it,
                contentDescription = place.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(ChatStyle.inset))
            )
        }
        Text(place.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (where.isNotEmpty()) Text(where, color = ChatStyle.muted, style = small, maxLines = 1)
        if (state.selected?.placeId == place.placeId) Text("기준으로 고름", color = ChatStyle.blue, style = small)
        place.closingNotice?.let { Text(it, color = ChatStyle.caution, style = small) }
        place.visitCondition?.type?.let { Text(it.label, color = ChatStyle.visit, style = small) }
        lines.forEach {
            Text(it.text, color = lineColor(it.kind), style = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text("자세히 보기", color = ChatStyle.blue, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun Quotes(
    label: String,
    citations: List<Citation>,
    key: String,
    expanded: Set<String>,
    onExpand: (String) -> Unit
) {
    if (citations.isEmpty()) return
    val tag = "${key}_quotes"
    TextButton(
        onClick = { onExpand(tag) },
        modifier = Modifier.testTag(tag)
    ) { Text("$label ${citations.size}개") }
    if (tag in expanded) {
        citations.forEach {
            Text(
                plainText(it.quote),
                modifier = Modifier.padding(start = ChatStyle.gap, bottom = ChatStyle.small),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

internal fun isWebUrl(url: String): Boolean {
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
