package com.ns125la.carwith.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class AppVersionInfo(
    val versionName: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val updatedAt: String,
    val notes: String
)

object PortalApiClient {

    const val PORTAL_URL = "https://ns125la.cloud/"
    private const val VERSION_API_URL = "https://ns125la.cloud/api/version"
    private const val LOGS_API_URL = "https://ns125la.cloud/api/logs"
    private const val APP_LOG_TOKEN = "ns125la-carwith-log-2026"
    private const val TIMEOUT_MS = 12_000
    private const val MAX_LOG_CHARS = 300_000

    suspend fun fetchLatestVersion(): Result<AppVersionInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(VERSION_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()
                if (code !in 200..299) {
                    error("HTTP $code")
                }
                val json = JSONObject(body)
                if (!json.optBoolean("ok", false)) {
                    error(json.optString("error", "服务返回异常"))
                }
                val versionName = json.optString("versionName", "").trim()
                val apkUrl = json.optString("apkUrl", "").trim()
                if (versionName.isEmpty() || apkUrl.isEmpty()) {
                    error("服务器暂未发布安装包")
                }
                AppVersionInfo(
                    versionName = versionName,
                    apkName = json.optString("apkName", ""),
                    apkUrl = apkUrl,
                    apkSize = json.optLong("apkSize", 0L),
                    updatedAt = json.optString("updatedAt", ""),
                    notes = json.optString("notes", "")
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun uploadLogs(
        appVersion: String,
        device: String,
        note: String,
        logText: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedLog = if (logText.length > MAX_LOG_CHARS) {
                "[...已截取最后 ${MAX_LOG_CHARS / 1000}K 字符...]\n" + logText.takeLast(MAX_LOG_CHARS)
            } else {
                logText
            }
            val payload = JSONObject().apply {
                put("appVersion", appVersion)
                put("device", device)
                put("note", note)
                put("log", trimmedLog)
            }.toString().toByteArray(Charsets.UTF_8)

            val conn = (URL(LOGS_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-App-Token", APP_LOG_TOKEN)
                setFixedLengthStreamingMode(payload.size)
            }
            try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()
                if (code !in 200..299) {
                    error("HTTP $code")
                }
                val json = JSONObject(body)
                if (!json.optBoolean("ok", false)) {
                    error(json.optString("error", "上报失败"))
                }
                json.optString("id", "").ifBlank { "OK" }
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Compares two semantic version strings (e.g. "0.3.4" vs "0.3.3").
     * Returns > 0 if [remote] is newer than [local].
     */
    fun compareVersions(remote: String, local: String): Int {
        val rParts = Regex("\\d+").findAll(remote).map { it.value.toIntOrNull() ?: 0 }.toList()
        val lParts = Regex("\\d+").findAll(local).map { it.value.toIntOrNull() ?: 0 }.toList()
        val maxLen = maxOf(rParts.size, lParts.size, 3)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val lv = lParts.getOrElse(i) { 0 }
            if (rv != lv) return rv.compareTo(lv)
        }
        return 0
    }
}
