package com.ns125la.carwith.config

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Parses Wi-Fi credentials from dashboard / standard QR code payloads.
 *
 * Supported formats:
 *  1. Standard Wi-Fi QR: WIFI:T:WPA;S:DIRECT-LA-016700;P:12345678;;
 *  2. JSON payload: {"ssid":"DIRECT-LA-016700","password":"12345678","ip":"192.168.13.1"}
 *  3. URL query / key-value pairs: ...?ssid=DIRECT-LA-016700&pwd=12345678&ip=192.168.13.1
 *  4. Plain-text fallback: single DIRECT-xxx SSID or two-line "SSID\nPASS"
 */
object WifiQrParser {

    data class ParsedWifiConfig(
        val ssid: String,
        val passphrase: String? = null,
        val dashboardIp: String? = null
    )

    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun parse(raw: String): ParsedWifiConfig? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("WIFI:", ignoreCase = true)) {
            return parseStandardWifiQr(text)
        }
        if (text.startsWith("{") && text.endsWith("}")) {
            parseJsonQr(text)?.let { return it }
        }
        if (text.contains("=") && (text.contains("?") || text.contains("&") || text.contains(";"))) {
            parseKeyValueQr(text)?.let { return it }
        }
        return parsePlainTextFallback(text)
    }

    private fun parseStandardWifiQr(text: String): ParsedWifiConfig? {
        val body = text.substring(5)
        var ssid: String? = null
        var password: String? = null

        val fields = splitUnescaped(body, ';')
        for (field in fields) {
            if (field.isEmpty()) continue
            val colonIdx = indexOfUnescaped(field, ':')
            if (colonIdx <= 0) continue
            val key = field.substring(0, colonIdx).trim().uppercase()
            val value = unescapeWifiValue(field.substring(colonIdx + 1))
            when (key) {
                "S" -> if (value.isNotEmpty()) ssid = value
                "P" -> if (value.isNotEmpty()) password = value
            }
        }
        return ssid?.let { ParsedWifiConfig(ssid = it, passphrase = password) }
    }

    private fun parseJsonQr(text: String): ParsedWifiConfig? {
        // Lightweight regex key-value extractor so unit tests run on pure JVM without org.json stubs
        val pairs = mutableMapOf<String, String>()
        val pairRegex = Regex(""""([^"]+)"\s*:\s*"((?:\\.|[^"\\])*)"""")
        for (m in pairRegex.findAll(text)) {
            val k = m.groupValues[1].trim().lowercase()
            val v = m.groupValues[2]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .trim()
            if (v.isNotEmpty()) pairs[k] = v
        }
        val ssid = firstNonBlank(pairs, "ssid", "wifiname", "wifi_name", "apname", "name") ?: return null
        val pwd = firstNonBlank(pairs, "password", "passphrase", "pwd", "wifipwd", "wifi_pwd", "psk", "key")
        val ip = firstNonBlank(pairs, "ip", "host", "gateway", "dashboardip", "dashboard_ip")
            ?.takeIf { IPV4_REGEX.matches(it) }
        return ParsedWifiConfig(ssid = ssid, passphrase = pwd, dashboardIp = ip)
    }

    private fun parseKeyValueQr(text: String): ParsedWifiConfig? {
        val query = text.substringAfter('?', text)
        val pairs = mutableMapOf<String, String>()
        for (token in query.split('&', ';', '\n', '\r')) {
            val eqIdx = token.indexOf('=')
            if (eqIdx <= 0) continue
            val k = token.substring(0, eqIdx).trim().lowercase()
            val rawVal = token.substring(eqIdx + 1).trim()
            val v = runCatching {
                URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawVal).trim()
            if (v.isNotEmpty()) pairs[k] = v
        }
        val ssid = firstNonBlank(pairs, "ssid", "s", "wifiname", "wifi_name", "ap", "name") ?: return null
        val pwd = firstNonBlank(pairs, "password", "passphrase", "pwd", "p", "wifipwd", "wifi_pwd", "psk")
        val ip = firstNonBlank(pairs, "ip", "host", "gateway", "dashboardip")
            ?.takeIf { IPV4_REGEX.matches(it) }
        return ParsedWifiConfig(ssid = ssid, passphrase = pwd, dashboardIp = ip)
    }

    private fun parsePlainTextFallback(text: String): ParsedWifiConfig? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val first = lines[0]
        if (first.startsWith("DIRECT-", ignoreCase = true) ||
            first.startsWith("LA-", ignoreCase = true) ||
            first.startsWith("Carbit-", ignoreCase = true)
        ) {
            val pwd = lines.getOrNull(1)?.takeIf { it.length in 8..63 }
            return ParsedWifiConfig(ssid = first, passphrase = pwd)
        }
        return null
    }

    private fun firstNonBlank(map: Map<String, String>, vararg keys: String): String? {
        for (k in keys) {
            val v = map[k]
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun splitUnescaped(input: String, delimiter: Char): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var escaped = false
        for (ch in input) {
            if (escaped) {
                sb.append('\\').append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == delimiter) {
                out.add(sb.toString())
                sb.setLength(0)
            } else {
                sb.append(ch)
            }
        }
        if (escaped) sb.append('\\')
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun indexOfUnescaped(input: String, target: Char): Int {
        var escaped = false
        for (i in input.indices) {
            val ch = input[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == target) {
                return i
            }
        }
        return -1
    }

    private fun unescapeWifiValue(value: String): String {
        val sb = StringBuilder(value.length)
        var escaped = false
        for (ch in value) {
            if (escaped) {
                sb.append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else {
                sb.append(ch)
            }
        }
        if (escaped) sb.append('\\')
        return sb.toString()
    }
}
