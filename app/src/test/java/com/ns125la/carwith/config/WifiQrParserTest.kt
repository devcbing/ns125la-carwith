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
