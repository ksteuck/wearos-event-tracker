package com.example.eventtracker.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId

interface KeyValueStore {
    fun getString(key: String, default: String): String
    fun putString(key: String, value: String)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

class SharedPreferencesStore(
    private val prefs: SharedPreferences
) : KeyValueStore {
    override fun getString(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getBoolean(key: String, default: Boolean): Boolean =
        prefs.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}

data class TrackerSettings(
    val scriptUrl: String = DEFAULT_SCRIPT_URL,
    val secretToken: String = DEFAULT_SECRET_TOKEN,
    val defaultLabel: String = TrackedEvent.DEFAULT_LABEL,
    val autoSync: Boolean = true
) {
    val isConfigured: Boolean
        get() = scriptUrl.trim().startsWith("https://")

    companion object {
        const val DEFAULT_SCRIPT_URL = ""
        const val DEFAULT_SECRET_TOKEN = ""
    }
}

sealed class RecordResult {
    data class Recorded(val event: TrackedEvent) : RecordResult()
    data class Cooldown(val remainingMs: Long, val lastEvent: TrackedEvent) : RecordResult()
}

class EventRepository(
    private val eventsFile: File,
    private val settingsStore: KeyValueStore
) {
    private val lock = Any()
    private val _events = MutableStateFlow(loadEventsFromDisk())
    val events: StateFlow<List<TrackedEvent>> = _events.asStateFlow()

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<TrackerSettings> = _settings.asStateFlow()

    fun tryRecordEvent(
        label: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_COOLDOWN_MS
    ): RecordResult {
        val resolvedLabel = label?.takeIf { it.isNotBlank() }
            ?: _settings.value.defaultLabel.ifBlank { TrackedEvent.DEFAULT_LABEL }
        synchronized(lock) {
            val existing = loadEventsFromDisk()
            val latest = existing.maxByOrNull { it.timestampEpochMs }
            if (latest != null && nowMs >= latest.timestampEpochMs) {
                val elapsed = nowMs - latest.timestampEpochMs
                if (elapsed < cooldownMs) {
                    return RecordResult.Cooldown(
                        remainingMs = cooldownMs - elapsed,
                        lastEvent = latest
                    )
                }
            }
            val event = TrackedEvent(
                timestampEpochMs = nowMs,
                label = resolvedLabel
            )
            val updated = listOf(event) + existing
            saveEventsToDisk(updated)
            _events.value = updated
            return RecordResult.Recorded(event)
        }
    }

    fun recordEvent(
        label: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): TrackedEvent {
        val resolvedLabel = label?.takeIf { it.isNotBlank() }
            ?: _settings.value.defaultLabel.ifBlank { TrackedEvent.DEFAULT_LABEL }
        val event = TrackedEvent(
            timestampEpochMs = nowMs,
            label = resolvedLabel
        )
        synchronized(lock) {
            val updated = listOf(event) + loadEventsFromDisk()
            saveEventsToDisk(updated)
            _events.value = updated
        }
        return event
    }

    fun getPendingEvents(): List<TrackedEvent> = synchronized(lock) {
        loadEventsFromDisk().filter { !it.synced }
    }

    fun getAllEvents(): List<TrackedEvent> = synchronized(lock) {
        loadEventsFromDisk()
    }

    fun getLatestEvent(): TrackedEvent? = synchronized(lock) {
        loadEventsFromDisk().maxByOrNull { it.timestampEpochMs }
    }

    fun getTodayCount(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Int {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        return synchronized(lock) {
            loadEventsFromDisk().count { event ->
                Instant.ofEpochMilli(event.timestampEpochMs).atZone(zoneId).toLocalDate() == today
            }
        }
    }

    fun markSynced(
        ids: Set<String>,
        syncedAtMs: Long = System.currentTimeMillis()
    ) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val updated = loadEventsFromDisk().map { event ->
                if (event.id in ids) {
                    event.copy(synced = true, syncedAtEpochMs = syncedAtMs)
                } else {
                    event
                }
            }
            saveEventsToDisk(updated)
            _events.value = updated
        }
    }

    fun deleteEvent(id: String) {
        synchronized(lock) {
            val updated = loadEventsFromDisk().filterNot { it.id == id }
            saveEventsToDisk(updated)
            _events.value = updated
        }
    }

    fun clearSynced() {
        synchronized(lock) {
            val updated = loadEventsFromDisk().filterNot { it.synced }
            saveEventsToDisk(updated)
            _events.value = updated
        }
    }

    fun updateSettings(newSettings: TrackerSettings) {
        synchronized(lock) {
            settingsStore.putString(KEY_SCRIPT_URL, newSettings.scriptUrl.trim())
            settingsStore.putString(KEY_SECRET_TOKEN, newSettings.secretToken.trim())
            settingsStore.putString(
                KEY_DEFAULT_LABEL,
                newSettings.defaultLabel.trim().ifBlank { TrackedEvent.DEFAULT_LABEL }
            )
            settingsStore.putBoolean(KEY_AUTO_SYNC, newSettings.autoSync)
            _settings.value = loadSettings()
        }
    }

    fun refreshFromDisk() {
        synchronized(lock) {
            _events.value = loadEventsFromDisk()
            _settings.value = loadSettings()
        }
    }

    private fun loadSettings(): TrackerSettings {
        return TrackerSettings(
            scriptUrl = settingsStore.getString(KEY_SCRIPT_URL, TrackerSettings.DEFAULT_SCRIPT_URL),
            secretToken = settingsStore.getString(KEY_SECRET_TOKEN, TrackerSettings.DEFAULT_SECRET_TOKEN),
            defaultLabel = settingsStore.getString(KEY_DEFAULT_LABEL, TrackedEvent.DEFAULT_LABEL),
            autoSync = settingsStore.getBoolean(KEY_AUTO_SYNC, true)
        )
    }

    private fun loadEventsFromDisk(): List<TrackedEvent> {
        if (!eventsFile.exists()) return emptyList()
        return runCatching {
            val text = eventsFile.readText()
            TrackedEvent.listFromJsonString(text)
                .sortedByDescending { it.timestampEpochMs }
        }.getOrDefault(emptyList())
    }

    private fun saveEventsToDisk(events: List<TrackedEvent>) {
        eventsFile.parentFile?.mkdirs()
        eventsFile.writeText(TrackedEvent.listToJsonString(events))
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 1_000L
        private const val PREFS_NAME = "event_tracker_prefs"
        private const val EVENTS_FILE = "tracked_events.json"
        private const val KEY_SCRIPT_URL = "script_url"
        private const val KEY_SECRET_TOKEN = "secret_token"
        private const val KEY_DEFAULT_LABEL = "default_label"
        private const val KEY_AUTO_SYNC = "auto_sync"

        @Volatile
        private var instance: EventRepository? = null

        fun getInstance(context: Context): EventRepository {
            return instance ?: synchronized(this) {
                instance ?: EventRepository(
                    eventsFile = File(context.applicationContext.filesDir, EVENTS_FILE),
                    settingsStore = SharedPreferencesStore(
                        context.applicationContext.getSharedPreferences(
                            PREFS_NAME,
                            Context.MODE_PRIVATE
                        )
                    )
                ).also { instance = it }
            }
        }
    }
}
