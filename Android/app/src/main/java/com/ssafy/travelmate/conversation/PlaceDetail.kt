package com.ssafy.travelmate.conversation

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ssafy.travelmate.common.components.base.BasePopup
import com.ssafy.travelmate.common.components.base.ChatStyle

internal data class PlaceDetail(val place: Place, val texts: PlaceTexts)

internal fun Reply?.placeDetail(placeId: Long?): PlaceDetail? {
    val confirmed = this?.places?.firstOrNull { it.placeId == placeId }
    val place = confirmed ?: this?.partlyConfirmed?.items?.firstOrNull { it.placeId == placeId } ?: return null
    val notes = if (confirmed != null) this?.notes else this?.partlyConfirmed?.placeNotes
    return PlaceDetail(place, placeTexts(place.description, notes.linesFor(place.placeId)))
}

@Composable
internal fun PlacePopup(detail: PlaceDetail, state: ConversationState, actions: PlaceActions, onClose: () -> Unit) {
    val (place, texts) = detail
    val key = "place_${place.placeId}"
    val image = place.imageUrl?.takeIf { isWebUrl(it) }
    BasePopup(
        tag = "${key}_detail",
        onClose = onClose,
        picture = {
            if (image != null) {
                AsyncImage(
                    model = image,
                    contentDescription = place.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(190.dp)
                )
            }
        },
        actions = {
            OutlinedButton(
                onClick = { actions.onSelect(place) },
                modifier = Modifier.weight(1f).testTag("${key}_pick")
            ) {
                val selected = state.selected?.placeId == place.placeId
                Text(if (selected) "기준으로 고름" else "여기를 기준으로", color = ChatStyle.blue, maxLines = 1)
            }
            if (place.position() != null) {
                Button(
                    onClick = { actions.onRoute(place) },
                    enabled = !state.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = ChatStyle.blue, contentColor = Color.White),
                    modifier = Modifier.weight(1f).testTag("${key}_route")
                ) { Text("경로 보기", maxLines = 1) }
            }
        }
    ) {
        // 사진이 없으면 닫기 단추가 이름 옆에 놓인다.
        Text(
            place.name,
            modifier = Modifier.padding(end = if (image == null) 48.dp else 0.dp),
            style = MaterialTheme.typography.titleLarge
        )
        Text(areaLabel(place.region, place.city), style = MaterialTheme.typography.bodySmall)
        val distance = placeDistance(place, state.reply?.location, state.here)
        if (distance.isNotEmpty()) Text(distance, color = ChatStyle.blue)
        place.walkableFact?.let { Text(it, color = ChatStyle.green) }
        place.closingNotice?.let { Text(it, color = ChatStyle.caution) }
        place.visitCondition?.let { condition ->
            Text(condition.type?.label.orEmpty(), color = ChatStyle.visit)
            ExternalLink("출처: ${condition.source}", condition.sourceUrl, "${key}_source")
            condition.quote?.let { Text(plainText(it), style = MaterialTheme.typography.bodySmall) }
        }
        if (texts.lines.isNotEmpty()) Text("추천 이유", style = MaterialTheme.typography.titleSmall)
        else if (state.busy) Text("추천 이유를 정리하고 있어요…", color = ChatStyle.muted)
        texts.lines.forEachIndexed { index, line ->
            Text(line.text, color = lineColor(line.kind), style = MaterialTheme.typography.bodyMedium)
            Quotes("원문", line.citations, "${key}_note_$index", state.expanded, actions.onExpand)
        }
        if (texts.introduction.isNotEmpty()) {
            Text("소개", style = MaterialTheme.typography.titleSmall)
            Text(texts.introduction, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
