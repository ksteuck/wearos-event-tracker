package com.example.eventtracker.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

data class TrackedEvent(
    val id: String = UUID.randomUUID().toString(),
    val timestampEpochMs: Long,
    val label: String = DEFAULT_LABEL,
    val synced: Boolean = false,
    val syncedAtEpochMs: Long? = null
) {
    fun timestampIso(): String = Instant.ofEpochMilli(timestampEpochMs).toString()

    fun localDateTimeString(zoneId: ZoneId = ZoneId.systemDefault()): String {
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        return Instant.ofEpochMilli(timestampEpochMs)
            .atZone(zoneId)
            .format(formatter)
    }

    fun shortTimeString(zoneId: ZoneId = ZoneId.systemDefault()): String {
        val formatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        return Instant.ofEpochMilli(timestampEpochMs)
            .atZone(zoneId)
            .format(formatter)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampEpochMs", timestampEpochMs)
        put("label", label)
        put("synced", synced)
        if (syncedAtEpochMs != null) {
            put("syncedAtEpochMs", syncedAtEpochMs)
        }
    }

    companion object {
        const val DEFAULT_LABEL = "Event"

        fun fromJson(obj: JSONObject): TrackedEvent {
            return TrackedEvent(
                id = obj.getString("id"),
                timestampEpochMs = obj.getLong("timestampEpochMs"),
                label = obj.optString("label", DEFAULT_LABEL),
                synced = obj.optBoolean("synced", false),
                syncedAtEpochMs = if (obj.has("syncedAtEpochMs") && !obj.isNull("syncedAtEpochMs")) {
                    obj.getLong("syncedAtEpochMs")
                } else {
                    null
                }
            )
        }

        fun listToJsonString(events: List<TrackedEvent>): String {
            val array = JSONArray()
            events.forEach { array.put(it.toJson()) }
            return array.toString()
        }

        fun listFromJsonString(json: String): List<TrackedEvent> {
            if (json.isBlank()) return emptyList()
            val array = JSONArray(json)
            return buildList(array.length()) {
                for (i in 0 until array.length()) {
                    add(fromJson(array.getJSONObject(i)))
                }
            }
        }
    }
}
