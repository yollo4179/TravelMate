package com.ssafy.travelmate.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssafy.travelmate.BuildConfig
import com.ssafy.travelmate.common.components.MapContent
import com.ssafy.travelmate.common.components.MapMarker
import com.ssafy.travelmate.common.components.base.BaseTag
import com.ssafy.travelmate.common.components.base.ChatStyle
import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate

internal fun Reply?.mapPlaces(): List<Place> =
    (this?.places.orEmpty() + this?.partlyConfirmed?.items.orEmpty())
        .filter { it.position() != null }
        .distinctBy { it.placeId }

@Composable
internal fun MapScreen(viewModel: ConversationViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val places = remember(state.reply) { state.reply.mapPlaces() }
    val focused = places.firstOrNull { it.placeId == state.mapPlaceId }
        ?: places.firstOrNull { it.placeId == state.selected?.placeId }
    Column(Modifier.fillMaxSize()) {
        RecommendationMap(
            state = state,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("map_content"),
            onPlace = viewModel::focusPlace,
            onError = viewModel::setMapError
        )
        Column(
            Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(ChatStyle.inset),
            verticalArrangement = Arrangement.spacedBy(ChatStyle.small)
        ) {
            if (places.isEmpty()) Text("대화에서 장소를 추천받으면 여기에 보여요")
            if (focused != null) {
                Text(focused.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("map_place"))
                Row(horizontalArrangement = Arrangement.spacedBy(ChatStyle.gap)) {
                    OutlinedButton(
                        enabled = !state.busy,
                        onClick = { viewModel.showRoute(focused) },
                        modifier = Modifier.testTag("map_route")
                    ) { Text("경로 보기") }
                    BaseTag(
                        text = "여기를 기준으로",
                        selected = state.selected?.placeId == focused.placeId,
                        modifier = Modifier.testTag("map_pick"),
                        onClick = { viewModel.select(focused) }
                    )
                }
                state.route?.let { Text(it.summary, modifier = Modifier.testTag("map_route_summary")) }
            }
        }
    }
}

@Composable
internal fun RecommendationMap(
    state: ConversationState,
    modifier: Modifier,
    onPlace: (Place) -> Unit,
    onError: (String?) -> Unit,
    onMove: ((Position) -> Unit)? = null
) {
    val error = if (BuildConfig.KAKAO_NATIVE_APP_KEY.isBlank()) {
        "카카오 지도 키가 없어 지도를 표시할 수 없습니다."
    } else state.mapError
    if (error != null) {
        Box(modifier.padding(ChatStyle.inset)) {
            Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("conversation_map_error"))
        }
        return
    }
    val center = state.filters.center
    val places = remember(state.reply) { state.reply.mapPlaces().associateBy { it.placeId } }
    val markers = remember(places) {
        places.values.mapNotNull { place ->
            val position = place.position() ?: return@mapNotNull null
            MapMarker(place.placeId, Coordinate(position.latitude, position.longitude))
        }
    }
    MapContent(
        modifier = modifier,
        pins = listOf(center.latitude to center.longitude),
        markers = markers,
        selectedPlaceId = state.mapPlaceId?.takeIf { it in places } ?: state.selected?.placeId,
        focusCoordinate = Coordinate(center.latitude, center.longitude),
        radiusMeters = state.filters.radius.takeIf { onMove != null },
        routePath = state.route?.path.orEmpty(),
        onPinMoved = onMove?.let { move -> { latitude, longitude -> move(Position(latitude, longitude)) } },
        onPlaceSelected = { id -> places[id]?.let(onPlace) },
        onUnavailable = onError
    )
}
