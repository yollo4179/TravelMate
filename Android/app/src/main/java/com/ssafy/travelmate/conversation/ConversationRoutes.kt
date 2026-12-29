package com.ssafy.travelmate.conversation

import com.google.gson.JsonObject
import com.ssafy.travelmate.base.parseAuthError
import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import retrofit2.HttpException
import java.util.Locale

enum class WalkwayPreference { BROAD_FIRST }
private enum class RouteStatus { OK }

data class RouteDisplay(
    val summary: String,
    val path: List<Coordinate> = emptyList()
)

internal suspend fun ConversationApi.routes(
    origin: Position,
    destination: Position,
    name: String
): RouteDisplay = coroutineScope {
    val coordinates = mapOf(
        "originLatitude" to origin.latitude,
        "originLongitude" to origin.longitude,
        "destinationLatitude" to destination.latitude,
        "destinationLongitude" to destination.longitude
    )
    val walk = async {
        routeResult("도보") { walkway(coordinates, WalkwayPreference.BROAD_FIRST).walkwayDisplay() }
    }
    val transit = async {
        routeResult("대중교통") { transport(coordinates).transportDisplay() }
    }
    val walking = walk.await()
    RouteDisplay("${name}까지 ${walking.summary} · ${transit.await().summary}", walking.path)
}

private suspend fun routeResult(
    label: String,
    request: suspend () -> RouteDisplay
): RouteDisplay = try {
    request()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    RouteDisplay("$label 조회 실패: ${routeFailureText(failure)}")
}

private fun routeFailureText(failure: Exception): String {
    if (failure !is HttpException) return "서버에 연결하지 못했어요"
    val status = failure.code()
    if (status == 401 || status == 403) return "로그인이 필요해요"
    val error = failure.response()?.errorBody()?.use { parseAuthError(it.string()) }
    if (error == null || error.code.isNullOrBlank()) return "서버 오류 $status"
    return "${error.message} (${error.code})"
}

private fun JsonObject.walkwayDisplay(): RouteDisplay {
    val status = requireNotNull(string("status"))
    if (status != RouteStatus.OK.name) return RouteDisplay("도보 경로 없음 ($status)")
    val minutes = requireNotNull(number("durationMinutes"))
    val meters = requireNotNull(number("distanceMeters"))
    val path = elements("legs").flatMap { it.asJsonObject.elements("steps") }
        .flatMap { it.asJsonObject.elements("path") }
        .map { point ->
            val pair = point.asJsonArray
            Coordinate(lat = pair[1].asDouble, lon = pair[0].asDouble)
        }
    val distance = String.format(Locale.ROOT, "%.1f", meters / 1000.0)
    return RouteDisplay("도보 ${minutes}분 · ${distance}km", path)
}

private fun JsonObject.transportDisplay(): RouteDisplay {
    val minutes = elements("routes").mapNotNull { it.asJsonObject.number("durationMinutes") }.minOrNull()
    if (minutes == null) {
        val status = requireNotNull(string("status"))
        return RouteDisplay("대중교통 경로 없음 ($status)")
    }
    return RouteDisplay("대중교통 ${minutes}분")
}
