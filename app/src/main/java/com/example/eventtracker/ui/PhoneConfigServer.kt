package com.example.eventtracker.ui

import com.example.eventtracker.data.TrackerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

class PhoneConfigServer(
    private val currentSettings: () -> TrackerSettings,
    private val onSaveSettings: (TrackerSettings) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null

    fun start(port: Int = 8765): String? {
        stop()
        val ip = findLocalIpv4Address() ?: return null
        val socket = ServerSocket(port)
        serverSocket = socket
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope

        acceptJob = serverScope.launch {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    launch { handleClient(client) }
                } catch (_: Exception) {
                    break
                }
            }
        }
        return "http://$ip:${socket.localPort}"
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private suspend fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 5_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestBytes = readHttpRequest(input)
            val requestText = requestBytes.toString(Charsets.UTF_8)
            if (requestText.isBlank()) return

            val headerEnd = requestText.indexOf("\r\n\r\n")
            val headerPart = if (headerEnd >= 0) requestText.substring(0, headerEnd) else requestText
            val bodyPart = if (headerEnd >= 0) requestText.substring(headerEnd + 4) else ""

            val requestLine = headerPart.lineSequence().firstOrNull().orEmpty()
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()

            val responseHtml = if (method == "POST" && path.startsWith("/save")) {
                val form = parseFormUrlEncoded(bodyPart)
                val existing = currentSettings()
                val newUrl = form["scriptUrl"]?.trim().orEmpty().ifEmpty { existing.scriptUrl }
                val newSecret = form["secretToken"]?.trim().orEmpty().ifEmpty { existing.secretToken }
                val newLabel = form["defaultLabel"]?.trim().orEmpty().ifEmpty { existing.defaultLabel }
                val newAutoSync = form.containsKey("autoSync")

                val updated = TrackerSettings(
                    scriptUrl = newUrl,
                    secretToken = newSecret,
                    defaultLabel = newLabel,
                    autoSync = newAutoSync
                )
                withContext(Dispatchers.Main) {
                    onSaveSettings(updated)
                }
                buildSavedHtml()
            } else {
                buildFormHtml(currentSettings())
            }

            val bodyBytes = responseHtml.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/html; charset=UTF-8\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)

            socket.getOutputStream().apply {
                write(headers)
                write(bodyBytes)
                flush()
            }
        }
    }

    private fun readHttpRequest(input: BufferedInputStream): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        var contentLength = 0
        var headerEndIndex = -1

        while (true) {
            val read = input.read(chunk)
            if (read == -1) break
            buffer.write(chunk, 0, read)
            val current = buffer.toByteArray()
            if (headerEndIndex == -1) {
                val text = current.toString(Charsets.UTF_8)
                val idx = text.indexOf("\r\n\r\n")
                if (idx >= 0) {
                    headerEndIndex = idx + 4
                    contentLength = extractContentLength(text.substring(0, idx))
                }
            }
            if (headerEndIndex != -1 && current.size >= headerEndIndex + contentLength) {
                break
            }
        }
        return buffer.toByteArray()
    }

    private fun extractContentLength(headers: String): Int {
        return headers.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(":")
            ?.trim()
            ?.toIntOrNull()
            ?: 0
    }

    companion object {
        internal fun parseFormUrlEncoded(body: String): Map<String, String> {
            if (body.isBlank()) return emptyMap()
            return body.split("&")
                .mapNotNull { pair ->
                    val idx = pair.indexOf('=')
                    if (idx <= 0) return@mapNotNull null
                    val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                    val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    key to value
                }
                .toMap()
        }

        internal fun findLocalIpv4Address(): String? {
            return runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList()
                    ?.flatMap { it.inetAddresses.toList() }
                    ?.firstOrNull { addr ->
                        !addr.isLoopbackAddress &&
                            addr is Inet4Address &&
                            addr.isSiteLocalAddress
                    }
                    ?.hostAddress
            }.getOrNull()
        }

        private fun escapeHtml(text: String): String {
            return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
        }

        private fun buildFormHtml(settings: TrackerSettings): String {
            val checkedAttr = if (settings.autoSync) "checked" else ""
            val urlValue = escapeHtml(settings.scriptUrl)
            val labelValue = escapeHtml(settings.defaultLabel)
            val secretPlaceholder = if (settings.secretToken.isNotBlank()) {
                "Leave blank to keep existing secret"
            } else {
                "Optional: matches SECRET_TOKEN in Code.gs"
            }
            return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1" />
                  <title>Wear OS Event Tracker Setup</title>
                  <style>
                    body { font-family: system-ui, sans-serif; background: #111; color: #f1f3f4; margin: 0; padding: 24px 16px; }
                    .card { max-width: 460px; margin: 0 auto; background: #1e1f22; border-radius: 14px; padding: 20px; }
                    h1 { font-size: 1.25rem; margin: 0 0 16px; color: #a8c7fa; }
                    label { display: block; font-size: 0.85rem; color: #b0b8c4; margin: 12px 0 6px; }
                    input[type="text"], input[type="url"], input[type="password"] {
                      width: 100%; box-sizing: border-box; padding: 10px 12px; border-radius: 8px;
                      border: 1px solid #444; background: #121316; color: #fff; font-size: 0.95rem;
                    }
                    .row { display: flex; align-items: center; gap: 10px; margin: 16px 0; }
                    button {
                      width: 100%; padding: 12px; border: 0; border-radius: 10px;
                      background: #a8c7fa; color: #062e6f; font-weight: 600; font-size: 1rem; cursor: pointer;
                    }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>Wear OS Event Tracker</h1>
                    <form method="POST" action="/save">
                      <label for="scriptUrl">Google Apps Script Web App URL</label>
                      <input id="scriptUrl" name="scriptUrl" type="url" value="$urlValue"
                             placeholder="https://script.google.com/macros/s/.../exec" required />

                      <label for="secretToken">Secret Token (optional)</label>
                      <input id="secretToken" name="secretToken" type="password"
                             placeholder="$secretPlaceholder" />

                      <label for="defaultLabel">Default Event Label</label>
                      <input id="defaultLabel" name="defaultLabel" type="text" value="$labelValue" placeholder="Event" />

                      <div class="row">
                        <input id="autoSync" name="autoSync" type="checkbox" value="1" $checkedAttr />
                        <label for="autoSync" style="margin:0;">Auto-sync on tap</label>
                      </div>

                      <button type="submit">Save to Watch</button>
                    </form>
                  </div>
                </body>
                </html>
            """.trimIndent()
        }

        private fun buildSavedHtml(): String {
            return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1" />
                  <title>Saved</title>
                  <style>
                    body { font-family: system-ui, sans-serif; background: #111; color: #81c995;
                           display: flex; align-items: center; justify-content: center; height: 100vh; margin: 0; }
                    .box { text-align: center; padding: 24px; background: #1e1f22; border-radius: 14px; }
                    p { color: #e8eaed; }
                  </style>
                </head>
                <body>
                  <div class="box">
                    <h2>✓ Saved to Watch</h2>
                    <p>You can close this tab now.</p>
                  </div>
                </body>
                </html>
            """.trimIndent()
        }
    }
}
