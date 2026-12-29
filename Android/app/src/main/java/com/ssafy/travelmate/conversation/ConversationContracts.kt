package com.ssafy.travelmate.conversation

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.ssafy.travelmate.data.remote.dto.requests.plan.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class Intent(val label: String) {
    AUTO("자동 판단"),
    RECOMMENDATION("후보 추천"),
    PLAN("일정 만들기"),
    CONVERSATION("대화")
}

enum class Role { USER, ASSISTANT }
enum class PreviousUse { CONTEXT, REPEAT, WHOLE_REGION, WITHOUT_BODY_CONDITION }
enum class ReplyType { TEXT, PLACES, RECOMMENDATION_JOB, PLANNING_JOB, DRAFT, ERROR }
enum class JobStatus { QUEUED, RUNNING, SUCCEEDED, FAILED }
enum class LocationStatus {
    OK, NEED_LOCATION, AMBIGUOUS_PLACE, NO_RESULTS, PLACE_NOT_FOUND,
    OUTSIDE_COVERAGE, LOCATION_LOOKUP_FAILED, INVALID_RANGE, UNSUPPORTED_TRAVEL_MODE
}
enum class LocationType { CURRENT_LOCATION, ADMIN_AREA, NAMED_PLACE, SELECTED_PLACE, NONE }
enum class VisitConditionType(val label: String) {
    RESERVATION_REQUIRED("예약 필요"),
    MEMBERS_ONLY("회원 전용")
}

data class RadiusBounds(val min: Int, val max: Int)
data class Region(val region: String, val available: Boolean, val cities: List<String>)
data class Options(val radius: RadiusBounds, val areas: List<Region>)

internal const val OPTIONS_ERROR = "서버의 메타데이터 계약을 불러오지 못했습니다."
internal const val CONTRACT_ERROR = "서버 응답 계약이 맞지 않습니다. 이전 서버 버전이 아닌지 확인해 주세요."

internal fun JsonObject.string(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

internal fun JsonObject.number(key: String): Int? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

internal fun JsonObject.objectAt(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

internal fun JsonObject.arrayAt(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
internal fun JsonObject.elements(key: String): Iterable<JsonElement> = arrayAt(key) ?: emptyList()

fun parseOptions(response: JsonObject): Options {
    val intents = response.arrayAt("intents")?.map { it.asString }.orEmpty()
    require(intents.size == Intent.entries.size && intents.toSet() == Intent.entries.map { it.name }.toSet())
    val radius = requireNotNull(response.objectAt("radiusMeters"))
    val min = requireNotNull(radius.number("min"))
    val max = requireNotNull(radius.number("max"))
    require(min > 0 && max >= min)
    val areas = response.objectAt("catalog")?.elements("areas")?.map {
        val area = it.asJsonObject
        Region(
            region = requireNotNull(area.string("region")),
            available = area.get("available").asBoolean,
            cities = area.elements("cities").map { city -> city.asString }
        )
    }.orEmpty()
    return Options(RadiusBounds(min, max), areas)
}

data class LiLiAsset(
    val emotion: String,
    val file: String,
    val usage: String,
    val visual_description: String,
    val sha256: String
)

class LiLiCatalog private constructor(val assets: Map<String, LiLiAsset>) {
    fun avatar(emotion: String?): LiLiAsset = assets[emotion.orEmpty()] ?: assets.values.first()

    companion object {
        fun parse(json: String): LiLiCatalog {
            val gson = Gson()
            val entries = gson.fromJson(json, JsonObject::class.java).getAsJsonArray("assets")
                .map { gson.fromJson(it, LiLiAsset::class.java) }
            val assets = entries.associateBy { it.emotion }
            require(assets.isNotEmpty() && assets.size == entries.size)
            return LiLiCatalog(assets)
        }
    }
}

data class Position(val latitude: Double, val longitude: Double) {
    override fun toString() = "Position[hidden]"
}

data class SearchFilters(
    val region: String = "",
    val city: String = "",
    val category: String? = null,
    val themes: String = "",
    val useArea: Boolean = false,
    val center: Position = Position(37.5666, 126.9784),
    val radius: Int = 2000
) {
    fun context(bounds: RadiusBounds?): SearchContext {
        val area = if (useArea) {
            requireNotNull(bounds) { "서버의 반경 범위를 불러온 뒤 다시 시도해 주세요." }
            require(
                center.latitude in -90.0..90.0 && center.longitude in -180.0..180.0 &&
                    radius in bounds.min..bounds.max
            ) {
                "위도·경도와 반경 %,d~%,dm를 확인해 주세요.".format(Locale.KOREA, bounds.min, bounds.max)
            }
            Circle(AreaType.CIRCLE, Coordinate(center.latitude, center.longitude), radius)
        } else null
        return SearchContext(
            region = region.trim().ifEmpty { null },
            city = city.trim().ifEmpty { null },
            category = category?.takeIf { it.isNotEmpty() },
            area = area,
            themes = themes.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        )
    }
}

data class Circle(val type: AreaType, val center: Coordinate, val radiusMeters: Int)
data class SearchContext(
    val region: String?,
    val city: String?,
    val category: String?,
    val area: Circle?,
    val themes: List<String>,
    val excludePlaceIds: List<Long> = emptyList()
)

data class PlanningTimes(val startAt: String = "", val endAt: String = "") {
    fun request(context: SearchContext): GeneratePlanRequest? {
        if (startAt.isEmpty() || endAt.isEmpty()) return null
        val circle = requireNotNull(context.area) { "일정 생성을 위해 기준 핀과 반경을 설정해 주세요." }
        val start = parseTime(startAt)
        val end = parseTime(endAt)
        require(start != null && end != null && start.before(end)) { "일정 시작·종료 시간을 확인해 주세요." }
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return GeneratePlanRequest(
            context = PlanContext(
                area = PlanArea(center = circle.center, radiusMeters = circle.radiusMeters),
                origin = PlanLocation(circle.center, "선택한 기준 핀", LocationSource.SELECTED_POINT),
                startAt = format.format(start),
                endAt = format.format(end),
                transportMode = TransportMode.WALK,
                objective = PlanObjective.DURATION,
                preferences = TravelPreferences(themes = context.themes),
                additionalRequest = null,
                unknownHoursPolicy = UnknownHoursPolicy.ALLOW_WITH_WARNING
            )
        )
    }

    private fun parseTime(value: String): Date? {
        val pattern = if (value.length == 16) "yyyy-MM-dd'T'HH:mm" else "yyyy-MM-dd'T'HH:mm:ssXXX"
        val parser = SimpleDateFormat(pattern, Locale.ROOT).apply { isLenient = false }
        val position = java.text.ParsePosition(0)
        return parser.parse(value, position)?.takeIf { position.index == value.length }
    }
}

data class HistoryMessage(val role: Role, val content: String)
data class PreviousSearch(val jobId: String, val use: String)
data class SearchLocation(
    val current: Position? = null,
    val selectedPlaceId: Long? = null,
    val kakaoPlaceId: String? = null,
    val radiusMeters: Int? = null,
    val previous: PreviousSearch? = null
) {
    fun orNull() = takeUnless {
        current == null && selectedPlaceId == null && kakaoPlaceId == null && radiusMeters == null && previous == null
    }
}

data class DisplayedResult(val resultId: String, val placeIds: List<Long>)
const val MAX_DISPLAYED_PLACES = 20
fun displayedResult(resultId: String?, places: List<Place>): DisplayedResult? {
    if (resultId.isNullOrBlank() || places.size !in 1..MAX_DISPLAYED_PLACES) return null
    val ids = places.map { it.placeId }
    if (ids.any { it <= 0 } || ids.distinct().size != ids.size) return null
    return DisplayedResult(resultId, ids)
}

data class Turn(
    val message: String,
    val history: List<HistoryMessage>,
    val searchContext: SearchContext,
    val intentHint: Intent,
    val planningRequest: GeneratePlanRequest?,
    val displayedResult: DisplayedResult?,
    val location: SearchLocation?
)
