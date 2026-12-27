package com.example.eventtracker.sync

import android.os.Build
import com.example.eventtracker.data.TrackedEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed class ExportResult {
    data class Success(val appended: Int, val skipped: Int) : ExportResult()
    data class Error(val message: String, val isRetryable: Boolean) : ExportResult()
}

class SheetsExporter(
    private val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
) {
    fun buildPayload(events: List<TrackedEvent>, secretToken: String): String {
        val eventsArray = JSONArray()
        events.forEach { event ->
            eventsArray.put(
                JSONObject().apply {
                    put("id", event.id)
                    put("timestampIso", event.timestampIso())
                    put("timestampEpochMs", event.timestampEpochMs)
                    put("localTime", event.localDateTimeString())
                    put("label", event.label)
                }
            )
        }
        return JSONObject().apply {
            if (secretToken.isNotBlank()) {
                put("token", secretToken)
            }
            put("device", deviceName.ifBlank { "WearOS" })
            put("events", eventsArray)
        }.toString()
    }

    fun exportEvents(
        scriptUrl: String,
        secretToken: String,
        events: List<TrackedEvent>
    ): ExportResult {
        if (events.isEmpty()) {
            return ExportResult.Success(appended = 0, skipped = 0)
        }
        val trimmedUrl = scriptUrl.trim()
        if (!trimmedUrl.startsWith("https://")) {
            return ExportResult.Error("Invalid Google Apps Script URL (must start with https://)", isRetryable = false)
        }

        val payload = buildPayload(events, secretToken)

        return try {
            val (statusCode, body) = postFollowingAppsScriptRedirect(trimmedUrl, payload)
            if (statusCode !in 200..299) {
                val retryable = statusCode >= 500 || statusCode == 429
                return ExportResult.Error("HTTP $statusCode: $body", isRetryable = retryable)
            }
            parseResponse(body, defaultCount = events.size)
        } catch (e: IOException) {
            ExportResult.Error("Network error: ${e.message ?: "connection failed"}", isRetryable = true)
        } catch (e: Exception) {
            ExportResult.Error("Export failed: ${e.message ?: "unknown error"}", isRetryable = false)
        }
    }

    internal fun parseResponse(body: String, defaultCount: Int): ExportResult {
        if (body.isBlank()) {
            return ExportResult.Success(appended = defaultCount, skipped = 0)
        }
        return runCatching {
            val json = JSONObject(body)
            val ok = json.optBoolean("ok", true)
            if (!ok) {
                val err = json.optString("error", "Apps Script returned ok=false")
                ExportResult.Error(err, isRetryable = false)
            } else {
                ExportResult.Success(
                    appended = json.optInt("appended", defaultCount),
                    skipped = json.optInt("skipped", 0)
                )
            }
        }.getOrElse {
            ExportResult.Error("Unexpected response from Apps Script: ${body.take(120)}", isRetryable = false)
        }
    }

    private fun postFollowingAppsScriptRedirect(urlString: String, payload: String): Pair<Int, String> {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }

        try {
            conn.outputStream.use { os ->
                os.write(payload.toByteArray(Charsets.UTF_8))
            }

            val code = conn.responseCode
            // Google Apps Script executes doPost() and returns 302 to script.googleusercontent.com
            if (code in listOf(301, 302, 303)) {
                val location = conn.getHeaderField("Location")
                if (!location.isNullOrBlank()) {
                    conn.disconnect()
                    return getRedirectTarget(location)
                }
            }

            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun getRedirectTarget(location: String): Pair<Int, String> {
        val redirectConn = (URL(location).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = redirectConn.responseCode
            val stream = if (code in 200..299) redirectConn.inputStream else redirectConn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            redirectConn.disconnect()
        }
    }
}
