package com.ns125la.carwith.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class ProtocolUnitTest {

    @Test
    fun cmdBaseHead_matchesCaptured10930Request() {
        val json = """{"phoneType":"Android","packageName":"com.sundirohonda.app"}"""
        val pkt = CmdBaseHead(
            cmdType = CmdBaseHead.CMD_MDNS_HANDSHAKE_REQ,
            payload = json.toByteArray(StandardCharsets.UTF_8)
        )
        val raw = pkt.toByteArray()

        // Verified against capture.pcap pkt#225:
        // 10 00 00 70  4C 00 00 00  5C 00 00 70  00 00 00 00
        assertEquals(76, raw.size)
        val expectedHeader = byteArrayOf(
            0x10, 0x00, 0x00, 0x70,
            0x4C, 0x00, 0x00, 0x00,
            0x5C, 0x00, 0x00, 0x70,
            0x00, 0x00, 0x00, 0x00
        )
        assertArrayEquals(expectedHeader, raw.copyOfRange(0, 16))

        val parsed = CmdBaseHead.readFrom(ByteArrayInputStream(raw))
        assertEquals(CmdBaseHead.CMD_MDNS_HANDSHAKE_REQ, parsed.cmdType)
        assertEquals(json, String(parsed.payload, StandardCharsets.UTF_8))
    }

    @Test
    fun rlyConfigCapture_encodesExpectedLittleEndianBytes() {
        val rly = RvProtocol.RlyConfigCapture(
            encoder = RvProtocol.ENCODER_H264,
            captureWidth = 800,
            captureHeight = 480,
            supportExtendProtocol = 0
        ).toByteArray()
        assertEquals(8, rly.size)
        assertArrayEquals(
            byteArrayOf(
                0x02, 0x00, 0x00, 0x00, // encoder = 2 (OEM H.264)
                0x20, 0x03,             // width = 800
                0xE0.toByte(), 0x01     // height = 480
            ),
            rly
        )
    }

    @Test
    fun packH264Frame_prependsLengthPlus8AndAppendsTimestamp() {
        val fakeNal = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65)
        val packed = RvProtocol.packH264Frame(fakeNal, 0x0102030405060708L, includeTimestamp = true)
        assertEquals(4 + fakeNal.size + 8, packed.size)
        // length = 5 + 8 = 13 (0x0D)
        assertArrayEquals(byteArrayOf(0x0D, 0x00, 0x00, 0x00), packed.copyOfRange(0, 4))
    }

    @Test
    fun packH264Frame_normalModeOmitsTimestamp() {
        val fakeNal = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65)
        val packed = RvProtocol.packH264Frame(fakeNal, 123456L, includeTimestamp = false)
        assertEquals(4 + fakeNal.size, packed.size)
        assertArrayEquals(byteArrayOf(0x05, 0x00, 0x00, 0x00), packed.copyOfRange(0, 4))
        assertArrayEquals(fakeNal, packed.copyOfRange(4, packed.size))
    }

    @Test
    fun parseAckFrames_readsSecondByteOfExtData() {
        assertEquals(0, RvProtocol.parseAckFrames(ByteArray(0)))
        assertEquals(0, RvProtocol.parseAckFrames(byteArrayOf(0x01)))
        assertEquals(5, RvProtocol.parseAckFrames(byteArrayOf(0x00, 0x05)))
    }

    @Test
    fun buildPhoneNotificationPayload_withoutIconHasZeroFlagAndJson() {
        val raw = CarbitServer.buildPhoneNotificationPayload(
            appName = "微信",
            title = "张三",
            content = "出发了吗",
            dateTime = "18:30",
            iconPngBytes = null
        )
        assertEquals(0.toByte(), raw[0])
        val json = String(raw, 1, raw.size - 1, StandardCharsets.UTF_8)
        assert(json.contains("\"appName\":\"微信\""))
        assert(json.contains("\"title\":\"张三\""))
        assert(json.contains("\"context\":\"出发了吗\""))
        assert(json.contains("\"dateTime\":\"18:30\""))
    }

    @Test
    fun buildPhoneNotificationPayload_withIconPrependsLeHeader() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D)
        val raw = CarbitServer.buildPhoneNotificationPayload(
            appName = "来电提醒",
            title = "13800138000",
            content = "正在来电",
            dateTime = "18:31",
            iconPngBytes = fakePng
        )
        // [0x01] + [2B LE format=1] + [4B LE len=5] + [5B png] + [json]
        assertArrayEquals(
            byteArrayOf(
                0x01,
                0x01, 0x00,
                0x05, 0x00, 0x00, 0x00
            ),
            raw.copyOfRange(0, 7)
        )
        assertArrayEquals(fakePng, raw.copyOfRange(7, 12))
        val json = String(raw, 12, raw.size - 12, StandardCharsets.UTF_8)
        assert(json.contains("\"context\":\"正在来电\""))
    }

    @Test
    fun rsaHuidHelper_encryptsAndDecryptsWithPublicKey() {
        val huid = "DC0D30363C41"
        val enc = RsaHuidHelper.encryptHuid(huid)
        val pubBytes = java.util.Base64.getDecoder().decode(RsaHuidHelper.publicKeyBase64)
        val pubKey = java.security.KeyFactory.getInstance("RSA")
            .generatePublic(java.security.spec.X509EncodedKeySpec(pubBytes))
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, pubKey)
        val dec = String(cipher.doFinal(java.util.Base64.getDecoder().decode(enc)), StandardCharsets.UTF_8)
        assertEquals(huid, dec)
    }

    @Test
    fun carbitServer_queryTimeReply_formatsClockAndTimezone() {
        val tz = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        // 2026-11-29 03:16:37.415 UTC == 2026-11-29 11:16:37.415 Asia/Shanghai
        val utcMs = 1795922197415L
        val payload = CarbitServer.buildQueryTimeReply(nowUtcMs = utcMs, timeZone = tz)
        val json = String(payload, StandardCharsets.UTF_8)
        assertTrue(json.contains("\"time\":$utcMs"))
        assertTrue(json.contains("\"currentTime\":${utcMs + 8 * 3600 * 1000L}"))
        assertTrue(json.contains("\"currentTimeZone\":\"Asia/Shanghai\""))
        assertTrue(json.contains("\"dateTime\":\"29.11.2026 11:16:37:415\""))
    }

    @Test
    fun carbitServer_queryGpsReply_statusFalseWhenNoFix() {
        val json = String(CarbitServer.buildQueryGpsReply(null), StandardCharsets.UTF_8)
        assertEquals("{\"status\":false}", json)
    }

    @Test
    fun carbitServer_queryGpsReply_matchesOemFieldOrderAndUnits() {
        val fix = DashboardGpsFix(
            longitude = 120.15,
            latitude = 30.25,
            speedMps = 8.5,
            altitudeMeters = 12.0,
            courseDegrees = 90.0,
            timeUtcMs = 1795922197415L,
            province = "浙江省",
            city = "杭州市",
            district = "西湖区",
            road = "灵隐路",
            number = "1号",
            poiName = "A\"口"
        )
        val json = String(CarbitServer.buildQueryGpsReply(fix), StandardCharsets.UTF_8)
        assertEquals(
            "{\"status\":true,\"longitude\":120.15,\"latitude\":30.25,\"speed\":8.5," +
                "\"altitude\":12.0,\"course\":90.0,\"time\":1795922197415," +
                "\"province\":\"浙江省\",\"city\":\"杭州市\",\"district\":\"西湖区\"," +
                "\"road\":\"灵隐路\",\"number\":\"1号\",\"poiname\":\"A\\\"口\"}",
            json
        )
    }
}
