package com.ssafy.travelmate.conversation

import com.google.gson.Gson
import com.google.gson.JsonObject

data class Citation(val quote: String)
data class Cut(val text: String, val emotion: String)
data class NoteLine(val kind: String, val text: String, val citations: List<Citation>)
data class PlaceNote(val placeId: Long, val lines: List<NoteLine>)
data class VisitCondition(val type: VisitConditionType?, val source: String, val sourceUrl: String?, val quote: String?)
data class Place(
    val placeId: Long,
    val name: String = "",
    val region: String? = null,
    val city: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val distanceMeters: Double? = null,
    val walkMinutes: Int? = null,
    val imageUrl: String? = null,
    val description: String? = null,
    val walkableFact: String? = null,
    val closingNotice: String? = null,
    val visitCondition: VisitCondition? = null
)

data class AppliedLocation(
    val type: LocationType?,
    val label: String,
    val radiusMeters: Int? = null,
    val walkMinutes: Int? = null
)
data class PlaceChoice(val name: String, val city: String?, val placeId: Long?, val kakaoPlaceId: String?)
data class KakaoAnchor(val name: String, val placeId: String?)
data class LocationGuide(
    val status: LocationStatus? = null,
    val applied: AppliedLocation? = null,
    val choices: List<PlaceChoice>? = null,
    val widerRadiusMeters: Int? = null,
    val kakaoAnchor: KakaoAnchor? = null
)
data class AccessGuide(val label: String, val url: String, val canIgnoreBodyCondition: Boolean)
data class Section(val items: List<Place>, val placeNotes: List<PlaceNote>?, val line: Cut?)

data class DraftStop(val sequence: Int, val name: String, val stayMinutes: Int, val explanation: String?)
data class DraftSummary(val title: String, val stops: List<DraftStop>, val warnings: List<String>)

private fun JsonObject.draftSummary(): DraftSummary {
    val stops = elements("pins").mapIndexed { index, pin ->
        val stop = pin.asJsonObject
        DraftStop(
            sequence = stop.number("sequence") ?: index + 1,
            name = stop.string("name").orEmpty(),
            stayMinutes = requireNotNull(stop.number("stayMinutes")) { CONTRACT_ERROR },
            explanation = stop.string("explanation")
        )
    }
    return DraftSummary(
        title = string("title").orEmpty(),
        stops = stops.sortedBy { it.sequence },
        warnings = elements("warnings").map { it.asString }
    )
}

data class SearchChoice(
    val label: String,
    val use: String = PreviousUse.REPEAT.name,
    val location: SearchLocation = SearchLocation(),
    val spoken: String = label
)

private val gson = Gson()

class Reply(val raw: JsonObject) {
    val type = ReplyType.entries.find { it.name == raw.string("type") }
    val message = raw.string("message").orEmpty()
    val emotion = raw.string("emotion").orEmpty()
    val intent = Intent.entries.find { it.name == raw.string("intent") }
    val jobId = raw.objectAt("data")?.string("jobId")
    val jobStatusText = raw.objectAt("data")?.string("status").orEmpty()
    val jobStatus = JobStatus.entries.firstOrNull { it.name == jobStatusText }
    val drafts = if (type == ReplyType.DRAFT) {
        raw.elements("items").map { it.asJsonObject.draftSummary() }
    } else emptyList()
    val primaryResultId = raw.string("primaryResultId")
    val location: LocationGuide? = gson.fromJson(raw.get("location"), LocationGuide::class.java)
    val accessGuide: AccessGuide? = gson.fromJson(raw.get("accessGuide"), AccessGuide::class.java)
    val partlyConfirmed: Section? = gson.fromJson(raw.get("partlyConfirmed"), Section::class.java)
    val unconfirmed: Section? = gson.fromJson(raw.get("unconfirmed"), Section::class.java)
    val places = if (type == ReplyType.PLACES) {
        raw.elements("items").map { gson.fromJson(it, Place::class.java) }
    } else emptyList()
    val citations = raw.elements("citations").map { gson.fromJson(it, Citation::class.java) }
    val notes = raw.elements("placeNotes").map { gson.fromJson(it, PlaceNote::class.java) }
    val cuts = raw.elements("dialogue").map { gson.fromJson(it, Cut::class.java) }
        .ifEmpty { listOf(Cut(message, emotion)) }
    val fallback = raw.string("messageSource") == "SERVER_FALLBACK" &&
        raw.string("termination").orEmpty() !in setOf("DAILY_LIMIT", "CREDIT_EXHAUSTED")

    fun choices(areas: List<Region>): List<SearchChoice> {
        val offered = raw.elements("nextSearches").mapNotNull {
            val option = it.asJsonObject
            val label = option.string("label") ?: return@mapNotNull null
            val use = option.string("use") ?: return@mapNotNull null
            SearchChoice(label, use)
        }
        return locationChoices(location, areas) + offered
    }
}

fun validateReply(raw: JsonObject, catalog: LiLiCatalog): Reply {
    val intent = raw.string("intent")
    require(
        !raw.string("message").isNullOrBlank() &&
            raw.arrayAt("items") != null && raw.arrayAt("citations") != null &&
            raw.string("emotion").orEmpty() in catalog.assets &&
            Intent.entries.any { it != Intent.AUTO && it.name == intent }
    ) { CONTRACT_ERROR }
    val reply = Reply(raw)
    require(reply.cuts.all { !it.text.isNullOrBlank() && it.emotion in catalog.assets }) { CONTRACT_ERROR }
    require(reply.type != ReplyType.RECOMMENDATION_JOB || !reply.jobId.isNullOrBlank()) { CONTRACT_ERROR }
    return reply
}

fun List<PlaceNote>?.linesFor(placeId: Long): List<NoteLine> =
    this?.firstOrNull { it.placeId == placeId }?.lines.orEmpty()
