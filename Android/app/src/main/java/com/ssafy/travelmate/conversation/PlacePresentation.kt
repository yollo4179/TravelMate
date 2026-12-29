package com.ssafy.travelmate.conversation

import java.util.Locale
import kotlin.math.*

fun Place.position(): Position? {
    val lat = latitude ?: return null
    val lon = longitude ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return Position(lat, lon)
}

fun districtLabel(city: String?): String {
    if (city.isNullOrEmpty()) return ""
    return if (city.length > 1 && city.last() in "시군구") city else "${city}구"
}

fun areaLabel(region: String?, city: String?): String =
    listOfNotNull(region, districtLabel(city)).filter { it.isNotEmpty() }.joinToString(" ")

private fun areaOf(city: String, areas: List<Region>): String =
    areaLabel(areas.singleOrNull { city in it.cities }?.region, city)

fun distanceLabel(meters: Double): String {
    if (meters < 1000) return "${meters.roundToInt()}m"
    val km = String.format(Locale.ROOT, "%.1f", meters / 1000)
    return km.removeSuffix(".0") + "km"
}

fun appliedLabel(location: LocationGuide?, areas: List<Region> = emptyList()): String {
    val applied = location?.applied ?: return ""
    if (applied.type == LocationType.ADMIN_AREA) return "${areaOf(applied.label, areas)} 안"
    val range = applied.walkMinutes?.let { "걸어서 ${it}분" }
        ?: applied.radiusMeters?.let { distanceLabel(it.toDouble()) } ?: return ""
    return "${applied.label}에서 $range 안"
}

fun scopeLabel(filters: SearchFilters, location: LocationGuide?, areas: List<Region> = emptyList()): String {
    val area = when {
        filters.region.isEmpty() -> "모든 지역"
        filters.city.isEmpty() -> "${filters.region} 전체"
        else -> areaLabel(filters.region, filters.city)
    }
    val applied = appliedLabel(location, areas)
    if (applied.isNotEmpty()) {
        return if (filters.region.isNotEmpty() && location?.applied?.type != LocationType.ADMIN_AREA) {
            "$area · $applied"
        } else applied
    }
    if (!filters.useArea) return area
    val radius = String.format(Locale.ROOT, "%.1f", filters.radius / 1000.0)
    return "$area · 지도 핀 반경 ${radius}km 안"
}

fun locationChoices(location: LocationGuide?, areas: List<Region> = emptyList()): List<SearchChoice> {
    if (location == null) return emptyList()
    val choices = location.choices.orEmpty().map { place ->
        val city = place.city
        val label = if (!city.isNullOrEmpty() && "($city)" !in place.name) {
            "${place.name} (${areaOf(city, areas)})"
        } else place.name
        val kakaoId = place.kakaoPlaceId
        SearchChoice(
            label = label,
            location = if (kakaoId != null) SearchLocation(kakaoPlaceId = kakaoId)
                else SearchLocation(selectedPlaceId = place.placeId),
            spoken = if (kakaoId != null) location.kakaoAnchor?.name ?: place.name else label
        )
    }
    val wider = location.widerRadiusMeters ?: return choices
    return choices + SearchChoice(
        label = "${distanceLabel(wider.toDouble())}로 넓혀서 찾기",
        location = SearchLocation(radiusMeters = wider)
    )
}

private const val EARTH_RADIUS_METERS = 6371008.8
private const val WALK_DETOUR = 1.3
private const val WALK_METERS_PER_MINUTE = 67

fun placeDistance(place: Place, location: LocationGuide?, here: Position?): String {
    var meters = place.distanceMeters
    var minutes = place.walkMinutes
    if (location?.applied?.type == LocationType.CURRENT_LOCATION && here != null) {
        val latitude = place.latitude ?: return ""
        val longitude = place.longitude ?: return ""
        val lat = Math.toRadians(latitude - here.latitude)
        val lon = Math.toRadians(longitude - here.longitude)
        val chord = sin(lat / 2).pow(2) + cos(Math.toRadians(here.latitude)) *
            cos(Math.toRadians(latitude)) * sin(lon / 2).pow(2)
        meters = 2 * EARTH_RADIUS_METERS * asin(sqrt(chord.coerceIn(0.0, 1.0)))
        minutes = ceil(meters * WALK_DETOUR / WALK_METERS_PER_MINUTE).toInt()
    }
    if (meters == null || !meters.isFinite()) return ""
    val distance = distanceLabel(meters)
    return if (minutes != null) "$distance · 걸어서 약 ${minutes}분" else distance
}

private val BLOCK_TAG = Regex("""<(br|/?p|/?div|/?li)\b[^<>]*>""", RegexOption.IGNORE_CASE)
private val HTML_TAG = Regex("</?[a-z][^<>]*>", RegexOption.IGNORE_CASE)
private val SPACES = Regex("[ \t]{2,}")
private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")
private val PUNCTUATION = Regex("""[^\p{L}\p{N}]""")

fun plainText(text: String?): String = text.orEmpty()
    .replace(BLOCK_TAG, " ")
    .replace(HTML_TAG, "")
    .replace(SPACES, " ")
    .trim()

fun sameSentence(left: String, right: String): Boolean {
    val first = left.replace(PUNCTUATION, "")
    val second = right.replace(PUNCTUATION, "")
    val short = if (first.length <= second.length) first else second
    val long = if (first.length <= second.length) second else first
    if (short.isEmpty()) return false
    val overlap = if (short in long) short.length else short.commonPrefixWith(long).length
    return overlap.toDouble() / long.length >= 0.8
}

data class PlaceTexts(val introduction: String, val lines: List<NoteLine>)

fun placeTexts(description: String?, notes: List<NoteLine>): PlaceTexts {
    val lines = notes.map { line ->
        line.copy(
            text = plainText(line.text),
            citations = line.citations.orEmpty().map { Citation(plainText(it.quote)) }
        )
    }
    val reasons = lines.flatMap { line ->
        listOf(line.text) + if (line.kind == "REASON") line.citations.map { it.quote } else emptyList()
    }
    val introduction = plainText(description).split(SENTENCE_END)
        .filterNot { sentence -> reasons.any { sameSentence(sentence, it) } }
    val shown = introduction + lines.map { it.text }
    return PlaceTexts(
        introduction = introduction.joinToString(" ").trim(),
        lines = lines.map { line ->
            line.copy(citations = line.citations.filterNot { citation ->
                citation.quote in line.text || shown.any { sameSentence(it, citation.quote) }
            })
        }
    )
}
