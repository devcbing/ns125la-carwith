package com.ns125la.carwith.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Manages Wi-Fi Direct / Direct-AP (DIRECT-LA-xxxxxx) connection and resolves the
 * local IPv4 + Network object so sockets bypass cellular/VPN routing while keeping 4G active.
 */
class P2pConnectionManager(
    private val context: Context,
    private val onLog: (String) -> Unit
) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    fun init() {
        if (channel == null && manager != null) {
            channel = manager.initialize(context, Looper.getMainLooper()) {
                onLog("WifiP2p channel disconnected")
            }
        }
    }

    /**
     * Connects directly to the dashboard's Wi-Fi Direct SoftAP (e.g. SSID=DIRECT-LA-016700, pwd=12345678)
     * using WifiNetworkSpecifier without replacing cellular 4G/5G internet.
     */
    fun connectToDirectAp(
        ssid: String,
        passphrase: String,
        onConnected: (network: Network, localAddr: InetAddress, gatewayIp: String) -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onFailed("WifiNetworkSpecifier 需要 Android 10+")
            return
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            onFailed("ConnectivityManager 不可用")
            return
        }

        disconnectDirectAp()
        onLog("正在直连车机热点: $ssid ...")

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(passphrase)
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            private var delivered = false

            override fun onAvailable(network: Network) {
                val lp = cm.getLinkProperties(network)
                deliverIfReady(network, lp)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                deliverIfReady(network, linkProperties)
            }

            override fun onUnavailable() {
                onFailed("直连车机热点失败/超时 (onUnavailable)")
            }

            override fun onLost(network: Network) {
                onLog("车机热点连接已断开 (onLost)")
            }

            private fun deliverIfReady(network: Network, lp: LinkProperties?) {
                if (delivered || lp == null) return
                val localV4 = lp.linkAddresses
                    .map { it.address }
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?: return
                val gw = lp.routes
                    .mapNotNull { it.gateway }
                    .firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }
                    ?.hostAddress
                    ?: "192.168.13.1"
                delivered = true
                onLog("车机热点已连接: local=${localV4.hostAddress}, gw=$gw")
                onConnected(network, localV4, gw)
            }
        }
        activeCallback = cb
        cm.requestNetwork(request, cb, 25_000)
    }

    fun disconnectDirectAp() {
        val cb = activeCallback ?: return
        activeCallback = null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers(onResult: (Boolean) -> Unit) {
        init()
        val ch = channel ?: return onResult(false)
        manager?.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onLog("P2P peer discovery started")
                onResult(true)
            }

            override fun onFailure(reason: Int) {
                onLog("P2P peer discovery failed: $reason")
                onResult(false)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfo(onInfo: (WifiP2pInfo?) -> Unit) {
        val ch = channel ?: return onInfo(null)
        manager?.requestConnectionInfo(ch) { info -> onInfo(info) }
    }

    /**
     * Finds the local IPv4 address on any active `p2p*` network interface (e.g. 192.168.13.20).
     */
    fun findLocalP2pAddress(): InetAddress? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        for (iface in ifaces) {
            if (!iface.isUp || iface.isLoopback) continue
            if (iface.name.contains("p2p", ignoreCase = true)) {
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr
                    }
                }
            }
        }
        return null
    }

    /**
     * Finds a non-cellular, non-VPN Network object (used for Network.bindSocket on Android 10+).
     */
    fun findWifiOrP2pNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                return net
            }
        }
        return null
    }

    fun formatDevice(device: WifiP2pDevice): String = "${device.deviceName} (${device.deviceAddress})"
}
