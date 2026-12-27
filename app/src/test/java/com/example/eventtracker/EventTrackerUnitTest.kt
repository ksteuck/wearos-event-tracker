package com.example.eventtracker

import com.example.eventtracker.data.EventRepository
import com.example.eventtracker.data.KeyValueStore
import com.example.eventtracker.data.TrackedEvent
import com.example.eventtracker.data.TrackerSettings
import com.example.eventtracker.sync.ExportResult
import com.example.eventtracker.sync.SheetsExporter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

class EventTrackerUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryKeyValueStore : KeyValueStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()

        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun putString(key: String, value: String) {
            strings[key] = value
        }

        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun putBoolean(key: String, value: Boolean) {
            booleans[key] = value
        }
    }

    @Test
    fun recordEvent_persistsAndCountsToday() {
        val file = File(tempFolder.root, "events.json")
        val repo = EventRepository(file, InMemoryKeyValueStore())

        val day1 = 1_700_000_000_000L
        val day1Later = day1 + 60_000L
        val day0 = day1 - 2 * 86_400_000L

        repo.recordEvent(label = "Coffee", nowMs = day0)
        repo.recordEvent(label = "Tap", nowMs = day1)
        val latest = repo.recordEvent(label = "Tap2", nowMs = day1Later)

        assertEquals(3, repo.getAllEvents().size)
        assertEquals(3, repo.getPendingEvents().size)
        assertEquals(latest.id, repo.getLatestEvent()?.id)
        assertEquals(2, repo.getTodayCount(nowMs = day1Later, zoneId = ZoneOffset.UTC))
    }

    @Test
    fun markSynced_andClearSynced_updatesStorage() {
        val file = File(tempFolder.root, "events.json")
        val repo = EventRepository(file, InMemoryKeyValueStore())

        val e1 = repo.recordEvent(nowMs = 1_700_000_000_000L)
        val e2 = repo.recordEvent(nowMs = 1_700_000_010_000L)

        repo.markSynced(setOf(e1.id), syncedAtMs = 1_700_000_020_000L)

        val pending = repo.getPendingEvents()
        assertEquals(1, pending.size)
        assertEquals(e2.id, pending.first().id)

        repo.clearSynced()
        val remaining = repo.getAllEvents()
        assertEquals(1, remaining.size)
        assertEquals(e2.id, remaining.first().id)
    }

    @Test
    fun settings_persistedAndValidated() {
        val file = File(tempFolder.root, "events.json")
        val store = InMemoryKeyValueStore()
        val repo = EventRepository(file, store)

        assertFalse(repo.settings.value.isConfigured)
        assertEquals("", repo.settings.value.scriptUrl)

        repo.updateSettings(
            TrackerSettings(
                scriptUrl = "https://script.google.com/macros/s/abc123/exec",
                secretToken = "secret",
                defaultLabel = "Check-in",
                autoSync = false
            )
        )

        val loaded = repo.settings.value
        assertTrue(loaded.isConfigured)
        assertEquals("Check-in", loaded.defaultLabel)
        assertFalse(loaded.autoSync)

        val recorded = repo.recordEvent()
        assertEquals("Check-in", recorded.label)
    }

    @Test
    fun sheetsExporter_buildsExpectedPayloadAndParsesResponse() {
        val exporter = SheetsExporter(deviceName = "Pixel Watch")
        val event = TrackedEvent(
            id = "uuid-123",
            timestampEpochMs = 1_700_000_000_000L,
            label = "Medication"
        )

        val json = JSONObject(exporter.buildPayload(listOf(event), secretToken = "tok-1"))
        assertEquals("tok-1", json.getString("token"))
        assertEquals("Pixel Watch", json.getString("device"))
        val arr = json.getJSONArray("events")
        assertEquals(1, arr.length())
        assertEquals("uuid-123", arr.getJSONObject(0).getString("id"))
        assertEquals("Medication", arr.getJSONObject(0).getString("label"))
        assertNotNull(arr.getJSONObject(0).getString("timestampIso"))

        val ok = exporter.parseResponse("""{"ok":true,"appended":1,"skipped":0}""", 1)
        assertEquals(ExportResult.Success(appended = 1, skipped = 0), ok)

        val err = exporter.parseResponse("""{"ok":false,"error":"Unauthorized"}""", 1)
        assertTrue(err is ExportResult.Error)
        assertEquals("Unauthorized", (err as ExportResult.Error).message)
    }

    @Test
    fun tryRecordEvent_enforcesOneSecondCooldown() {
        val file = File(tempFolder.root, "events.json")
        val repo = EventRepository(file, InMemoryKeyValueStore())

        val t0 = 1_700_000_000_000L
        val first = repo.tryRecordEvent(nowMs = t0)
        assertTrue(first is com.example.eventtracker.data.RecordResult.Recorded)

        val tooSoon = repo.tryRecordEvent(nowMs = t0 + 500L)
        assertTrue(tooSoon is com.example.eventtracker.data.RecordResult.Cooldown)
        assertEquals(500L, (tooSoon as com.example.eventtracker.data.RecordResult.Cooldown).remainingMs)
        assertEquals(1, repo.getAllEvents().size)

        val afterCooldown = repo.tryRecordEvent(nowMs = t0 + 1_000L)
        assertTrue(afterCooldown is com.example.eventtracker.data.RecordResult.Recorded)
        assertEquals(2, repo.getAllEvents().size)
    }

    @Test
    fun phoneConfigServer_parsesFormUrlEncodedPayload() {
        val body = "scriptUrl=https%3A%2F%2Fscript.google.com%2Fmacros%2Fs%2Fabc%2Fexec&secretToken=my+sec%21&defaultLabel=Coffee&autoSync=1"
        val parsed = com.example.eventtracker.ui.PhoneConfigServer.parseFormUrlEncoded(body)
        assertEquals("https://script.google.com/macros/s/abc/exec", parsed["scriptUrl"])
        assertEquals("my sec!", parsed["secretToken"])
        assertEquals("Coffee", parsed["defaultLabel"])
        assertEquals("1", parsed["autoSync"])
    }
}
