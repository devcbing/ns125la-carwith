package com.ns125la.carwith.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class P2pConnectionManagerTest {

    @Test
    fun extractDeviceToken_handlesDirectGoSdhAndDirectLa() {
        assertEquals("SDH-8321C1", P2pConnectionManager.extractDeviceToken("DIRECT-go-SDH-8321C1"))
        assertEquals("016700", P2pConnectionManager.extractDeviceToken("DIRECT-LA-016700"))
        assertEquals("MYCAR-123", P2pConnectionManager.extractDeviceToken("DIRECT-MYCAR-123"))
        assertEquals("", P2pConnectionManager.extractDeviceToken("   "))
    }

    @Test
    fun inferGatewayFromLocal_computesDotOneInSameSubnet() {
        val local49 = InetAddress.getByName("192.168.49.3")
        val local13 = InetAddress.getByName("192.168.13.20")
        assertEquals("192.168.49.1", P2pConnectionManager.inferGatewayFromLocal(local49))
        assertEquals("192.168.13.1", P2pConnectionManager.inferGatewayFromLocal(local13))
        assertNull(P2pConnectionManager.inferGatewayFromLocal(InetAddress.getByName("0.0.0.0")))
        assertNull(P2pConnectionManager.inferGatewayFromLocal(InetAddress.getByName("127.0.0.1")))
    }

    @Test
    fun interfaceOwnsP2pAddress_matchesDashboardInterfaceNotHomeWifi() {
        val p2p = InetAddress.getByName("192.168.49.2")
        val home = InetAddress.getByName("192.168.1.21")
        assertTrue(
            P2pConnectionManager.interfaceOwnsP2pAddress(p2p, "192.168.49.1", listOf(p2p))
        )
        assertFalse(
            P2pConnectionManager.interfaceOwnsP2pAddress(p2p, "192.168.49.1", listOf(home))
        )
        assertFalse(
            P2pConnectionManager.interfaceOwnsP2pAddress(p2p, "192.168.13.1", listOf(p2p))
        )
        assertFalse(
            P2pConnectionManager.interfaceOwnsP2pAddress(
                InetAddress.getByName("0.0.0.0"),
                "192.168.49.1",
                listOf(p2p)
            )
        )
    }

    @Test
    fun isSameSubnet24_checksFirstThreeOctets() {
        assertTrue(P2pConnectionManager.isSameSubnet24("192.168.49.3", "192.168.49.1"))
        assertFalse(P2pConnectionManager.isSameSubnet24("192.168.49.3", "192.168.13.1"))
    }

    @Test
    fun resolveDashboardIp_autoSwitchesWhenConfiguredIpIsOnDifferentSubnet() {
        val ns150Local = InetAddress.getByName("192.168.49.3")
        // Configured default 192.168.13.1 should automatically switch to 192.168.49.1
        assertEquals(
            "192.168.49.1",
            P2pConnectionManager.resolveDashboardIp("192.168.13.1", ns150Local, "192.168.49.1")
        )
        // Even if detectedGwIp is null or still 192.168.13.1, infer .1 from local address
        assertEquals(
            "192.168.49.1",
            P2pConnectionManager.resolveDashboardIp("192.168.13.1", ns150Local, "192.168.13.1")
        )
        assertEquals(
            "192.168.49.1",
            P2pConnectionManager.resolveDashboardIp("192.168.13.1", ns150Local, null)
        )
        // NS125LA on 192.168.13.x keeps 192.168.13.1
        val ns125Local = InetAddress.getByName("192.168.13.20")
        assertEquals(
            "192.168.13.1",
            P2pConnectionManager.resolveDashboardIp("192.168.13.1", ns125Local, "192.168.13.1")
        )
        // Custom same-subnet IP is preserved
        assertEquals(
            "192.168.49.2",
            P2pConnectionManager.resolveDashboardIp("192.168.49.2", ns150Local, "192.168.49.1")
        )
    }
}
