package com.ns125la.carwith.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.ns125la.carwith.protocol.DashboardGpsFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Keeps the latest phone fix for ECP_C2P_QUERY_GPS replies.
 * Address fields are filled when reverse geocoding succeeds; coordinates are sent either way.
 */
class DashboardLocationProvider(
    private val context: Context,
    private val onLog: (String) -> Unit
) {
    @Volatile
    var fix: DashboardGpsFix? = null
        private set

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            publish(location)
        }

        @Deprecated("Required on API 26-29")
        override fun onStatusChanged(provider: String, status: Int, extras: Bundle) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    private val geocodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var geocodeJob: Job? = null
    private var started = false
    private var loggedPermissionDenied = false
    private var loggedFix = false
    private var loggedAddress = false
    private var lastGeocodeAttemptMs = 0L
    private var lastGeocodeLat = Double.NaN
    private var lastGeocodeLon = Double.NaN

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (started) return true
        val fine = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            if (!loggedPermissionDenied) {
                loggedPermissionDenied = true
                onLog("定位权限未授予，仪表要定位时将回复 status=false")
            }
            return false
        }
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        started = true
        val last = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { provider ->
                runCatching {
                    if (manager.isProviderEnabled(provider)) manager.getLastKnownLocation(provider) else null
                }.getOrNull()
            }
            .maxByOrNull { it.time }
        if (last != null) publish(last)
        var registered = 0
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            val enabled = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
            if (!enabled) continue
            val ok = runCatching {
                manager.requestLocationUpdates(provider, UPDATE_INTERVAL_MS, 0f, listener, Looper.getMainLooper())
            }.onFailure { error ->
                onLog("定位更新失败($provider): ${error.message}")
            }.isSuccess
            if (ok) registered++
        }
        if (registered == 0) {
            onLog("系统定位开关未打开，仪表定位可能为空")
        } else {
            onLog("已开始采集定位，供仪表查询")
        }
        return true
    }

    fun stop() {
        if (!started) return
        started = false
        geocodeJob?.cancel()
        val manager = context.getSystemService(LocationManager::class.java)
        runCatching { manager?.removeUpdates(listener) }
    }

    private fun publish(location: Location) {
        val previous = fix
        val next = DashboardGpsFix(
            longitude = location.longitude,
            latitude = location.latitude,
            speedMps = if (location.hasSpeed()) location.speed.toDouble() else 0.0,
            altitudeMeters = if (location.hasAltitude()) location.altitude else 0.0,
            courseDegrees = if (location.hasBearing()) location.bearing.toDouble() else 0.0,
            timeUtcMs = if (location.time > 0L) location.time else System.currentTimeMillis(),
            province = previous?.province.orEmpty(),
            city = previous?.city.orEmpty(),
            district = previous?.district.orEmpty(),
            road = previous?.road.orEmpty(),
            number = previous?.number.orEmpty(),
            poiName = previous?.poiName.orEmpty()
        )
        fix = next
        if (!loggedFix) {
            loggedFix = true
            onLog(
                "已取得定位 %.5f,%.5f".format(Locale.US, next.latitude, next.longitude)
            )
        }
        maybeGeocode(next)
    }

    private fun maybeGeocode(sample: DashboardGpsFix) {
        if (!Geocoder.isPresent()) return
        val now = SystemClock.elapsedRealtime()
        val moved = !lastGeocodeLat.isFinite() ||
            distanceMeters(lastGeocodeLat, lastGeocodeLon, sample.latitude, sample.longitude) >= GEOCODE_MOVE_METERS
        val retryingTooSoon = lastGeocodeAttemptMs != 0L &&
            now - lastGeocodeAttemptMs < GEOCODE_RETRY_MS
        if (!moved || retryingTooSoon) return
        if (geocodeJob?.isActive == true) return
        lastGeocodeAttemptMs = now
        geocodeJob = geocodeScope.launch {
            val address = reverse(sample) ?: return@launch
            lastGeocodeLat = sample.latitude
            lastGeocodeLon = sample.longitude
            val current = fix ?: return@launch
            fix = current.copy(
                province = address.province,
                city = address.city,
                district = address.district,
                road = address.road,
                number = address.number,
                poiName = address.poiName
            )
            if (!loggedAddress) {
                loggedAddress = true
                onLog("定位地址: ${address.province}${address.city}${address.district}${address.road}")
            }
        }
    }

    private fun reverse(sample: DashboardGpsFix): AddressParts? {
        val geocoder = Geocoder(context, Locale.CHINA)
        val hit = runCatching {
            @Suppress("DEPRECATION")
            geocoder.getFromLocation(sample.latitude, sample.longitude, 1)?.firstOrNull()
        }.getOrNull() ?: return null
        return AddressParts(
            province = hit.adminArea.orEmpty(),
            city = hit.locality.orEmpty(),
            district = hit.subLocality.orEmpty(),
            road = hit.thoroughfare.orEmpty(),
            number = hit.subThoroughfare.orEmpty(),
            poiName = hit.featureName.orEmpty()
        )
    }

    private data class AddressParts(
        val province: String,
        val city: String,
        val district: String,
        val road: String,
        val number: String,
        val poiName: String
    )

    companion object {
        private const val UPDATE_INTERVAL_MS = 1_000L
        private const val GEOCODE_MOVE_METERS = 250f
        private const val GEOCODE_RETRY_MS = 60_000L

        private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
            val out = FloatArray(1)
            Location.distanceBetween(lat1, lon1, lat2, lon2, out)
            return out[0]
        }
    }
}
