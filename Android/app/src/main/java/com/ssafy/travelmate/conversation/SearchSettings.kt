package com.ssafy.travelmate.conversation

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ssafy.travelmate.BuildConfig
import com.ssafy.travelmate.common.components.MapContent
import com.ssafy.travelmate.common.components.MapMarker
import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

private const val RADIUS_STEP_METERS = 100

@Composable
internal fun SearchSettings(state: ConversationState, viewModel: ConversationViewModel) {
    val filters = state.filters
    val cities = state.areas.firstOrNull { it.region == filters.region }?.cities.orEmpty()
    val bounds = state.options?.radius
    val context = LocalContext.current
    Dialog(onDismissRequest = { viewModel.openSettings(false) }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("어디로 떠나볼까요?", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { viewModel.menu(SearchMenu.REGION) },
                            enabled = state.areas.isNotEmpty(),
                            modifier = Modifier.testTag("conversation_region")
                        ) { Text("지역 · ${filters.region.ifEmpty { "전체" }}") }
                        DropdownMenu(
                            expanded = state.menu == SearchMenu.REGION,
                            onDismissRequest = { viewModel.menu(null) }
                        ) {
                            DropdownMenuItem(
                                text = { Text("전체") },
                                onClick = {
                                    viewModel.setFilters(filters.copy(region = ""))
                                    viewModel.menu(null)
                                },
                                modifier = Modifier.testTag("region_all")
                            )
                            state.areas.forEach { area ->
                                DropdownMenuItem(
                                    text = { Text(if (area.available) area.region else "${area.region} (자료 없음)") },
                                    enabled = area.available,
                                    onClick = {
                                        viewModel.setFilters(filters.copy(region = area.region))
                                        viewModel.menu(null)
                                    },
                                    modifier = Modifier.testTag("region_${area.region}")
                                )
                            }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { viewModel.menu(SearchMenu.CITY) },
                            enabled = cities.isNotEmpty(),
                            modifier = Modifier.testTag("conversation_city")
                        ) { Text("구·군 · ${districtLabel(filters.city).ifEmpty { "전체" }}") }
                        DropdownMenu(
                            expanded = state.menu == SearchMenu.CITY,
                            onDismissRequest = { viewModel.menu(null) }
                        ) {
                            (listOf("") + cities).forEach { city ->
                                DropdownMenuItem(
                                    text = { Text(districtLabel(city).ifEmpty { "전체" }) },
                                    onClick = {
                                        viewModel.setFilters(filters.copy(city = city))
                                        viewModel.menu(null)
                                    },
                                    modifier = Modifier.testTag("city_${city.ifEmpty { "all" }}")
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = filters.themes,
                    onValueChange = { viewModel.setFilters(filters.copy(themes = it)) },
                    label = { Text("찾는 장소·분위기") },
                    placeholder = { Text("궁궐, 공원, 조용한 산책") },
                    supportingText = { Text("힌트 · 쉼표로 구분") },
                    modifier = Modifier.fillMaxWidth().testTag("conversation_themes")
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = filters.useArea,
                        onCheckedChange = { viewModel.setFilters(filters.copy(useArea = it)) },
                        enabled = bounds != null,
                        modifier = Modifier.testTag("conversation_use_area")
                    )
                    Text("기준 위치와 반경으로 제한", Modifier.padding(start = 8.dp))
                }
                Text(
                    "기준 위치 %.5f, %.5f".format(Locale.ROOT, filters.center.latitude, filters.center.longitude),
                    style = MaterialTheme.typography.bodySmall
                )
                state.selected?.let { place ->
                    val latitude = place.latitude
                    val longitude = place.longitude
                    if (latitude != null && longitude != null) {
                        TextButton(
                            onClick = { viewModel.movePin(Position(latitude, longitude)) },
                            modifier = Modifier.testTag("conversation_center_place")
                        ) { Text("${place.name}을 기준 위치로") }
                    }
                }
                if (filters.center != SearchFilters().center) {
                    TextButton(
                        onClick = { viewModel.movePin(SearchFilters().center) },
                        modifier = Modifier.testTag("conversation_center_reset")
                    ) { Text("서울시청으로 재설정") }
                }
                Text("여행 범위 %,dm".format(Locale.KOREA, filters.radius))
                if (bounds != null && bounds.min < bounds.max) {
                    Slider(
                        value = filters.radius.toFloat(),
                        onValueChange = {
                            val steps = ((it - bounds.min) / RADIUS_STEP_METERS).roundToInt()
                            val radius = (bounds.min + steps * RADIUS_STEP_METERS).coerceIn(bounds.min, bounds.max)
                            viewModel.setFilters(filters.copy(radius = radius))
                        },
                        valueRange = bounds.min.toFloat()..bounds.max.toFloat(),
                        modifier = Modifier.testTag("conversation_radius")
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("%,dm".format(Locale.KOREA, bounds.min))
                        Text("%,dm".format(Locale.KOREA, bounds.max))
                    }
                } else if (state.optionsError.isNotEmpty()) {
                    Text(state.optionsError, color = MaterialTheme.colorScheme.error)
                }
                RangeMap(state, viewModel)
                TextButton(
                    onClick = { viewModel.toggleExpanded("planning_times") },
                    modifier = Modifier.testTag("conversation_times")
                ) { Text("일정 조건 입력") }
                if ("planning_times" in state.expanded) {
                    val times = state.times
                    OutlinedButton(
                        onClick = { pickTime(context) { viewModel.setTimes(times.copy(startAt = it)) } },
                        modifier = Modifier.testTag("conversation_start")
                    ) { Text("시작 ${times.startAt.replace('T', ' ')}") }
                    OutlinedButton(
                        onClick = { pickTime(context) { viewModel.setTimes(times.copy(endAt = it)) } },
                        modifier = Modifier.testTag("conversation_end")
                    ) { Text("종료 ${times.endAt.replace('T', ' ')}") }
                    Text("이동 · 도보", style = MaterialTheme.typography.bodySmall)
                    Text("초안은 체류시간 등을 검사합니다. 실제 이동시간·운영시간은 별도 확인이 필요해요.")
                    if (times.startAt.isNotEmpty() || times.endAt.isNotEmpty()) {
                        TextButton(
                            onClick = { viewModel.setTimes(PlanningTimes()) },
                            modifier = Modifier.testTag("conversation_clear_times")
                        ) { Text("일정 조건 지우기") }
                    }
                }
                Button(
                    onClick = { viewModel.openSettings(false) },
                    modifier = Modifier.fillMaxWidth().testTag("conversation_settings_done")
                ) { Text("확인") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RangeMap(state: ConversationState, viewModel: ConversationViewModel) {
    val center = state.filters.center
    val places = remember(state.reply) {
        val reply = state.reply
        (reply?.places.orEmpty() + reply?.partlyConfirmed?.items.orEmpty()).associateBy { it.placeId }
    }
    val markers = remember(places) {
        places.values.mapNotNull { place ->
            val position = place.position() ?: return@mapNotNull null
            MapMarker(place.placeId, Coordinate(position.latitude, position.longitude))
        }
    }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(state.route != null) {
        if (state.route != null) requester.bringIntoView()
    }
    Column(
        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(requester),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("기준 핀과 검색 범위", style = MaterialTheme.typography.titleSmall)
        val unavailable = if (BuildConfig.KAKAO_NATIVE_APP_KEY.isBlank()) {
            "카카오 지도 키가 없어 좌표 보기로 표시합니다."
        } else state.mapError
        if (unavailable != null) {
            Text(unavailable, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("conversation_map_error"))
        } else {
            Text("지도를 눌러 핀을 옮기고, 장소 마커를 눌러 경로를 확인하세요.", style = MaterialTheme.typography.bodySmall)
            MapContent(
                modifier = Modifier.fillMaxWidth().height(224.dp).testTag("conversation_map"),
                pins = listOf(center.latitude to center.longitude),
                markers = markers,
                focusCoordinate = Coordinate(center.latitude, center.longitude),
                radiusMeters = state.filters.radius,
                routePath = state.route?.path.orEmpty(),
                onPinMoved = { latitude, longitude -> viewModel.movePin(Position(latitude, longitude)) },
                onPlaceSelected = { id -> places[id]?.let(viewModel::showRoute) },
                onUnavailable = viewModel::setMapError
            )
            Text("원은 검색 반경이며 도로·이동시간을 나타내지 않습니다.", style = MaterialTheme.typography.bodySmall)
        }
        state.route?.let {
            Text(it.summary, modifier = Modifier.testTag("conversation_route_summary"))
        }
    }
}

private fun pickTime(context: Context, onSelected: (String) -> Unit) {
    val now = Calendar.getInstance()
    DatePickerDialog(
        context,
        { _, year, month, day ->
            TimePickerDialog(
                context,
                { _, hour, minute ->
                    onSelected("%04d-%02d-%02dT%02d:%02d".format(Locale.ROOT, year, month + 1, day, hour, minute))
                },
                now.get(Calendar.HOUR_OF_DAY),
                now.get(Calendar.MINUTE),
                true
            ).show()
        },
        now.get(Calendar.YEAR),
        now.get(Calendar.MONTH),
        now.get(Calendar.DAY_OF_MONTH)
    ).show()
}
