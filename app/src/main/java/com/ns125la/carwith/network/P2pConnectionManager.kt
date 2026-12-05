package com.ns125la.carwith.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Dual-engine dashboard link manager:
 *  1. Native Wi-Fi Direct P2P (WifiP2pManager + WpsInfo.PBC, same path as OEM WifiDirectService):
 *     connects silently over dedicated `p2p-*` interface without touching primary Wi-Fi or showing
 *     the Android 10+ WifiNetworkSpecifier confirmation dialog.
 *  2. Direct-AP fallback (WifiNetworkSpecifier): connects to DIRECT-LA-xxxxxx SoftAP while keeping
 *     cellular 4G/5G active.
 */
class P2pConnectionManager(
    private val context: Context,
    private val onLog: (String) -> Unit
) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var p2pReceiver: BroadcastReceiver? = null
    private var p2pTimeoutRunnable: Runnable? = null
    private var p2pPollRunnable: Runnable? = null
    private var p2pRescanRunnable: Runnable? = null
    private var p2pAttemptId = 0

    fun init() {
        if (channel == null && manager != null) {
            channel = manager.initialize(context, Looper.getMainLooper()) {
                onLog("WifiP2p channel disconnected")
                channel = null
            }
        }
    }

    fun hasP2pPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Connects via native Android Wi-Fi Direct (WifiP2pManager) to the NS125LA dashboard.
     * Falls back cleanly via [onFailed] if P2P permission is missing or the dashboard peer
     * does not respond within [timeoutMs].
     */
    @SuppressLint("MissingPermission")
    fun connectViaWifiP2p(
        ssidHint: String,
        timeoutMs: Long = 6_500L,
        onConnected: (network: Network?, localAddr: InetAddress, gatewayIp: String) -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (!hasP2pPermission()) {
            onFailed("缺少 Wi-Fi Direct 权限")
            return
        }
        init()
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            onFailed("WifiP2pManager 不可用")
            return
        }

        cancelWifiP2pAttempt()
        val attempt = ++p2pAttemptId
        var connectRequested = false
        var finished = false

        fun finishSuccess(localAddr: InetAddress, gwIp: String, network: Network?) {
            if (finished || attempt != p2pAttemptId) return
            finished = true
            cleanupP2pListeners()
            onLog("原生 Wi-Fi Direct 已连通: local=${localAddr.hostAddress}, gw=$gwIp")
            onConnected(network, localAddr, gwIp)
        }

        fun finishFailure(reason: String) {
            if (finished || attempt != p2pAttemptId) return
            finished = true
            cleanupP2pListeners()
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            runCatching { mgr.cancelConnect(ch, null) }
            onFailed(reason)
        }

        fun pollForOutboundNetwork(
            localAddr: InetAddress,
            gwIp: String,
            dashboardIp: String,
            retriesLeft: Int
        ) {
            if (finished || attempt != p2pAttemptId) return
            val net = findOutboundNetwork(localAddr, dashboardIp)
            if (net != null || retriesLeft <= 0) {
                finishSuccess(localAddr, gwIp, net)
                return
            }
            val r = Runnable { pollForOutboundNetwork(localAddr, gwIp, dashboardIp, retriesLeft - 1) }
            p2pPollRunnable = r
            mainHandler.postDelayed(r, 250L)
        }

        fun pollForP2pInterface(retriesLeft: Int, fallbackGw: String) {
            if (finished || attempt != p2pAttemptId) return
            val localAddr = findLocalP2pAddress()
            if (localAddr != null) {
                val dashboardIp = resolveDashboardIp(fallbackGw, localAddr, fallbackGw)
                pollForOutboundNetwork(localAddr, fallbackGw, dashboardIp, retriesLeft = 8)
                return
            }
            if (retriesLeft <= 0) {
                finishFailure("P2P 组已建立但未获取到 p2p 网卡 IPv4")
                return
            }
            val r = Runnable { pollForP2pInterface(retriesLeft - 1, fallbackGw) }
            p2pPollRunnable = r
            mainHandler.postDelayed(r, 250L)
        }

        fun verifyConnectionInfo() {
            if (finished || attempt != p2pAttemptId) return
            mgr.requestConnectionInfo(ch) { info ->
                if (finished || attempt != p2pAttemptId) return@requestConnectionInfo
                if (info != null && info.groupFormed) {
                    val gw = info.groupOwnerAddress?.hostAddress ?: "192.168.13.1"
                    pollForP2pInterface(retriesLeft = 16, fallbackGw = gw)
                }
            }
        }

        fun tryConnectMatchingPeer(peers: Collection<WifiP2pDevice>) {
            if (finished || connectRequested || attempt != p2pAttemptId) return
            val peer = findMatchingPeer(peers, ssidHint) ?: return
            connectRequested = true
            val config = WifiP2pConfig().apply {
                deviceAddress = peer.deviceAddress
                wps.setup = WpsInfo.PBC
                groupOwnerIntent = 0
            }
            onLog("原生 P2P 发现仪表: ${peer.deviceName} (${peer.deviceAddress})，正在静默直连...")
            mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    onLog("原生 P2P 连接请求已发出，等待链路就绪...")
                    verifyConnectionInfo()
                }

                override fun onFailure(reason: Int) {
                    finishFailure("原生 P2P connect 失败 (reason=$reason)")
                }
            })
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (finished || attempt != p2pAttemptId) return
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        mgr.requestPeers(ch) { peerList ->
                            tryConnectMatchingPeer(peerList.deviceList)
                        }
                    }

                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        verifyConnectionInfo()
                    }
                }
            }
        }
        p2pReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }

        val timeoutTask = Runnable {
            finishFailure("原生 P2P 扫描/握手超时 (${timeoutMs}ms)")
        }
        p2pTimeoutRunnable = timeoutTask
        mainHandler.postDelayed(timeoutTask, timeoutMs)

        fun beginDiscovery() {
            if (finished || attempt != p2pAttemptId) return
            onLog("正在通过原生 Wi-Fi Direct 扫描仪表 (${ssidHint.ifBlank { "DIRECT-LA-*" }})...")
            mgr.requestPeers(ch) { list ->
                tryConnectMatchingPeer(list.deviceList)
            }
            mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    // Dashboard BLE often wakes a few seconds before its Wi-Fi Direct beacon;
                    // re-kick discovery once mid-window so first pre-connect succeeds cleanly.
                    if (timeoutMs >= 7_000L) {
                        val rescan = Runnable {
                            if (finished || connectRequested || attempt != p2pAttemptId) return@Runnable
                            runCatching { mgr.discoverPeers(ch, null) }
                        }
                        p2pRescanRunnable = rescan
                        mainHandler.postDelayed(rescan, 4_500L)
                    }
                }

                override fun onFailure(reason: Int) {
                    finishFailure("原生 P2P 扫描失败 (reason=$reason)")
                }
            })
        }

        // A formed group with no p2p IPv4 is a zombie left by a phone call. Reusing it
        // only burns the attempt waiting for an address that will not come back.
        mgr.requestGroupInfo(ch) { group ->
            if (finished || attempt != p2pAttemptId) return@requestGroupInfo
            if (group != null && matchesGroup(group, ssidHint) && findLocalP2pAddress() != null) {
                onLog("检测到已加入目标 P2P 组 (${group.networkName})，直接复用链路")
                verifyConnectionInfo()
                return@requestGroupInfo
            }
            if (group != null && matchesGroup(group, ssidHint)) {
                onLog("目标 P2P 组仍在但本机地址已消失 (${group.networkName})，先拆除再扫描")
                mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        beginDiscovery()
                    }

                    override fun onFailure(reason: Int) {
                        onLog("拆除残留 P2P 组失败 (reason=$reason)，继续扫描")
                        beginDiscovery()
                    }
                })
                return@requestGroupInfo
            }
            beginDiscovery()
        }
    }

    fun cancelWifiP2pAttempt() {
        p2pAttemptId++
        cleanupP2pListeners()
        val mgr = manager
        val ch = channel
        if (mgr != null && ch != null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            runCatching { mgr.cancelConnect(ch, null) }
        }
    }

    private fun cleanupP2pListeners() {
        p2pTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        p2pTimeoutRunnable = null
        p2pPollRunnable?.let { mainHandler.removeCallbacks(it) }
        p2pPollRunnable = null
        p2pRescanRunnable?.let { mainHandler.removeCallbacks(it) }
        p2pRescanRunnable = null
        p2pReceiver?.let {
            runCatching { context.unregisterReceiver(it) }
        }
        p2pReceiver = null
    }

    private fun matchesGroup(group: WifiP2pGroup, ssidHint: String): Boolean {
        val netName = group.networkName.orEmpty().uppercase()
        val ownerName = group.owner?.deviceName.orEmpty().uppercase()
        val target = ssidHint.trim().uppercase()
        if (target.isNotEmpty()) {
            val suffix = target.removePrefix("DIRECT-")
            val token = extractDeviceToken(target)
            if (netName.contains(target) ||
                netName.contains(suffix) ||
                ownerName.contains(suffix) ||
                (token.length >= 4 && (netName.contains(token) || ownerName.contains(token)))
            ) {
                return true
            }
        }
        return netName.startsWith("DIRECT-LA-") ||
            netName.contains("SDH-") ||
            ownerName.contains("LA-") ||
            ownerName.contains("SDH-") ||
            ownerName.contains("NS125") ||
            ownerName.contains("NS150")
    }

    private fun findMatchingPeer(peers: Collection<WifiP2pDevice>, ssidHint: String): WifiP2pDevice? {
        val target = ssidHint.trim().uppercase()
        val suffix = target.removePrefix("DIRECT-")
        val token = extractDeviceToken(target)
        if (suffix.length >= 4 || token.length >= 4) {
            peers.firstOrNull { peer ->
                val name = peer.deviceName.orEmpty().uppercase()
                name.contains(target) ||
                    (suffix.length >= 4 && name.contains(suffix)) ||
                    (token.length >= 4 && name.contains(token))
            }?.let { return it }
        }
        return peers.firstOrNull { peer ->
            val name = peer.deviceName.orEmpty().uppercase()
            name.startsWith("DIRECT-LA-") ||
                name.startsWith("LA-") ||
                name.contains("SDH-") ||
                name.contains("NS125") ||
                name.contains("NS150") ||
                name.contains("CARBIT") ||
                name.contains("C34M")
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
                val dhcpGw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    lp.dhcpServerAddress
                        ?.takeIf { !it.isAnyLocalAddress }
                        ?.hostAddress
                } else {
                    null
                }
                val routeGw = lp.routes
                    .mapNotNull { it.gateway }
                    .firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }
                    ?.hostAddress
                val gw = dhcpGw
                    ?: routeGw
                    ?: inferGatewayFromLocal(localV4)
                    ?: "192.168.13.1"
                delivered = true
                onLog("车机热点已连接: local=${localV4.hostAddress}, gw=$gw")
                onConnected(network, localV4, gw)
            }
        }
        activeCallback = cb
        cm.requestNetwork(request, cb)
    }

    fun disconnectDirectAp() {
        cancelWifiP2pAttempt()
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
     * Drops a half-dead Wi-Fi Direct group so the next auto-reconnect can form a new one
     * after a phone call tears the link down.
     */
    @SuppressLint("MissingPermission")
    fun dropP2pGroup() {
        init()
        cancelWifiP2pAttempt()
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.removeGroup(ch, null) }
    }

    /**
     * Drops the group and opens a fresh WifiP2p channel.
     * Honor leaves the old channel unable to discover peers after a call removes the p2p interface.
     */
    fun resetChannel() {
        val mgr = manager
        val ch = channel
        cancelWifiP2pAttempt()
        if (mgr != null && ch != null) {
            runCatching { mgr.removeGroup(ch, null) }
        }
        channel = null
        init()
    }

    /**
     * True when [host] is still assigned to an interface that is up.
     * A phone call that removes the p2p interface makes the bound address disappear.
     */
    fun isLocalAddressUp(host: String?): Boolean {
        val target = host?.trim().orEmpty()
        if (target.isEmpty() || target == "0.0.0.0") return false
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return false
        for (iface in ifaces) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr.hostAddress == target) return true
            }
        }
        return false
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
     * Network whose link address is the P2P interface on the dashboard subnet.
     * Returns null when that network is not registered yet, or when the only Wi-Fi
     * is another network such as home STA. Callers must then skip bindSocket.
     */
    fun findOutboundNetwork(localAddr: InetAddress, dashboardIp: String): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val addresses = cm.getLinkProperties(net)
                ?.linkAddresses
                ?.map { it.address }
                .orEmpty()
            if (interfaceOwnsP2pAddress(localAddr, dashboardIp, addresses)) {
                return net
            }
        }
        return null
    }

    fun formatDevice(device: WifiP2pDevice): String = "${device.deviceName} (${device.deviceAddress})"

    companion object {
        private val DIRECT_RANDOM_PREFIX_REGEX = Regex("^DIRECT-[A-Z0-9]{2}-")

        /**
         * Strips Wi-Fi Direct SSID prefixes (`DIRECT-` and optional 2-char GO prefix like `DIRECT-go-`)
         * so `DIRECT-go-SDH-8321C1` yields `SDH-8321C1` and `DIRECT-LA-016700` yields `LA-016700`.
         */
        fun extractDeviceToken(ssidHint: String): String {
            val upper = ssidHint.trim().uppercase()
            if (upper.isEmpty()) return ""
            val strippedRandom = DIRECT_RANDOM_PREFIX_REGEX.replaceFirst(upper, "")
            if (strippedRandom != upper && strippedRandom.isNotEmpty()) {
                return strippedRandom
            }
            return upper.removePrefix("DIRECT-")
        }

        /**
         * Infers the standard `.1` gateway IPv4 address for the local `/24` subnet
         * (e.g. `192.168.49.3` -> `192.168.49.1`).
         */
        fun inferGatewayFromLocal(localAddr: InetAddress?): String? {
            if (localAddr !is Inet4Address || localAddr.isLoopbackAddress || localAddr.isAnyLocalAddress) {
                return null
            }
            val bytes = localAddr.address
            if (bytes.size != 4) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            return "$b0.$b1.$b2.1"
        }

        /**
         * True when [networkAddresses] contains [localAddr], and that address is a real IPv4
         * on the same /24 as [dashboardIp]. Home Wi-Fi (for example 192.168.1.21) does not match
         * a dashboard at 192.168.49.1, so the 10930 socket is not pinned to it.
         */
        fun interfaceOwnsP2pAddress(
            localAddr: InetAddress?,
            dashboardIp: String,
            networkAddresses: List<InetAddress>
        ): Boolean {
            if (localAddr !is Inet4Address || localAddr.isAnyLocalAddress || localAddr.isLoopbackAddress) {
                return false
            }
            val localIp = localAddr.hostAddress ?: return false
            if (!isSameSubnet24(localIp, dashboardIp)) return false
            return networkAddresses.any { addr ->
                addr is Inet4Address && addr.hostAddress == localIp
            }
        }

        fun isSameSubnet24(ipA: String?, ipB: String?): Boolean {
            val partsA = ipA?.trim()?.split('.') ?: return false
            val partsB = ipB?.trim()?.split('.') ?: return false
            if (partsA.size != 4 || partsB.size != 4) return false
            return partsA[0] == partsB[0] && partsA[1] == partsB[1] && partsA[2] == partsB[2]
        }

        /**
         * Resolves the reachable dashboard IP for the current P2P / Direct-AP link.
         * If the configured IP (e.g. default `192.168.13.1`) is on a different `/24` subnet than
         * [localAddr] (e.g. `192.168.49.3` on NS150LA), automatically prefers [detectedGwIp] or the
         * `.1` gateway of [localAddr]'s subnet to prevent ENETUNREACH.
         */
        fun resolveDashboardIp(
            configuredIp: String,
            localAddr: InetAddress?,
            detectedGwIp: String? = null
        ): String {
            val trimmedConfigured = configuredIp.trim()
            val trimmedGw = detectedGwIp?.trim().orEmpty()
            val localIp = (localAddr as? Inet4Address)
                ?.takeIf { !it.isAnyLocalAddress && !it.isLoopbackAddress }
                ?.hostAddress

            if (localIp != null) {
                if (trimmedConfigured.isNotEmpty() && isSameSubnet24(trimmedConfigured, localIp)) {
                    return trimmedConfigured
                }
                if (trimmedGw.isNotEmpty() && isSameSubnet24(trimmedGw, localIp)) {
                    return trimmedGw
                }
                inferGatewayFromLocal(localAddr)?.let { return it }
            }

            if (trimmedConfigured.isNotEmpty()) return trimmedConfigured
            if (trimmedGw.isNotEmpty()) return trimmedGw
            return "192.168.13.1"
        }
    }
}
