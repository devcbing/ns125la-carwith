package com.ns125la.carwith.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiQrParserTest {

    @Test
    fun parseStandardWifiQr() {
        val cfg = WifiQrParser.parse("WIFI:T:WPA;S:DIRECT-LA-016700;P:12345678;;")
        assertEquals("DIRECT-LA-016700", cfg?.ssid)
        assertEquals("12345678", cfg?.passphrase)
        assertNull(cfg?.dashboardIp)
    }

    @Test
    fun parseStandardWifiQr_withEscapedCharactersAndDifferentOrder() {
        val cfg = WifiQrParser.parse("""wifi:P:ab\;cd\\ef;S:DIRECT-NS150\:01;T:WPA2;;""")
        assertEquals("DIRECT-NS150:01", cfg?.ssid)
        assertEquals("""ab;cd\ef""", cfg?.passphrase)
    }

    @Test
    fun parseJsonQr() {
        val cfg = WifiQrParser.parse("""{"ssid":"DIRECT-NS150LA-8888","pwd":"87654321","ip":"192.168.49.1"}""")
        assertEquals("DIRECT-NS150LA-8888", cfg?.ssid)
        assertEquals("87654321", cfg?.passphrase)
        assertEquals("192.168.49.1", cfg?.dashboardIp)
    }

    @Test
    fun parseUrlQueryQr() {
        val cfg = WifiQrParser.parse("https://carbit.example/connect?ssid=DIRECT-LA-999999&password=11223344&ip=192.168.13.1")
        assertEquals("DIRECT-LA-999999", cfg?.ssid)
        assertEquals("11223344", cfg?.passphrase)
        assertEquals("192.168.13.1", cfg?.dashboardIp)
    }

    @Test
    fun parseNwg150CarbitUrlQr() {
        val raw = "http://www.carbit.com.cn/downsdk/740/741/_sdk?modelid=49905&sn=NFXB&action=9&ssid=NWG150-4ee2e4&pwd=ca656cabc4&auth=wpa2-psk&mac=DC%3A0D%3A30%3A92%3AB1%3AF9&name=NWG150-4ee2e4"
        val cfg = WifiQrParser.parse(raw)
        assertEquals("NWG150-4ee2e4", cfg?.ssid)
        assertEquals("ca656cabc4", cfg?.passphrase)
        assertNull(cfg?.dashboardIp)
    }

    @Test
    fun parsePlainTextFallback() {
        val cfg = WifiQrParser.parse("DIRECT-LA-123456\n12345678")
        assertEquals("DIRECT-LA-123456", cfg?.ssid)
        assertEquals("12345678", cfg?.passphrase)
    }

    @Test
    fun parseUnrecognizedReturnsNull() {
        assertNull(WifiQrParser.parse("https://example.com/hello"))
        assertNull(WifiQrParser.parse(""))
    }
}
