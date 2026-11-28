package com.ns125la.carwith.display

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.view.Surface
import rikka.shizuku.Shizuku

/**
 * Creates and dynamically resizes a VirtualDisplay backed by the MediaCodec input Surface,
 * and launches Amap directly onto that display ID via Shizuku / ActivityOptions.
 */
class VirtualDisplayManager(private val context: Context) {

    private var virtualDisplay: VirtualDisplay? = null

    val displayId: Int
        get() = virtualDisplay?.display?.displayId ?: -1

    fun createDisplay(width: Int, height: Int, dpi: Int = 160, surface: Surface): Int {
        release()
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        virtualDisplay = dm.createVirtualDisplay(
            "NS125LA-CastDisplay",
            width,
            height,
            dpi,
            surface,
            flags
        )
        val id = displayId
        if (id > 0 && isShizukuReady()) {
            applyOrientationLockAsync(id)
        }
        return id
    }

    /**
     * Resizes the existing VirtualDisplay in-place and swaps its Surface without destroying
     * the displayId, allowing Amap to smoothly switch between landscape and portrait layouts
     * while preserving navigation/search state.
     */
    fun resizeOrCreateDisplay(width: Int, height: Int, dpi: Int = 160, surface: Surface): Int {
        val existing = virtualDisplay
        if (existing != null && displayId > 0) {
            existing.setSurface(surface)
            existing.resize(width, height, dpi)
            if (isShizukuReady()) {
                applyOrientationLockAsync(displayId)
            }
            return displayId
        }
        return createDisplay(width, height, dpi, surface)
    }

    private fun applyOrientationLockAsync(targetDisplayId: Int) {
        Thread {
            runShizukuCmd(arrayOf("wm", "set-ignore-orientation-request", "-d", targetDisplayId.toString(), "true"))
            runShizukuCmd(arrayOf("wm", "fixed-to-user-rotation", "-d", targetDisplayId.toString(), "enabled"))
            runShizukuCmd(arrayOf("wm", "user-rotation", "-d", targetDisplayId.toString(), "lock", "0"))
        }.start()
    }

    fun injectTap(x: Float, y: Float) {
        val id = displayId
        if (id <= 0 || !isShizukuReady()) return
        runShizukuCmd(arrayOf("input", "-d", id.toString(), "tap", x.toInt().toString(), y.toInt().toString()))
    }

    fun injectSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int = 180) {
        val id = displayId
        if (id <= 0 || !isShizukuReady()) return
        runShizukuCmd(
            arrayOf(
                "input", "-d", id.toString(), "swipe",
                x1.toInt().toString(), y1.toInt().toString(),
                x2.toInt().toString(), y2.toInt().toString(),
                durationMs.toString()
            )
        )
    }

    fun injectBackKey() {
        val id = displayId
        if (id <= 0 || !isShizukuReady()) return
        runShizukuCmd(arrayOf("input", "-d", id.toString(), "keyevent", "4"))
    }

    private fun runShizukuCmd(cmd: Array<String>): Boolean {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val proc = method.invoke(null, cmd, null, null) as Process
            proc.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(requestCode: Int = 1001): Boolean {
        return try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(requestCode)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Launches Amap (com.autonavi.minimap) onto the VirtualDisplay.
     */
    fun launchAppOnVirtualDisplay(packageName: String = "com.autonavi.minimap"): Boolean {
        val targetDisplayId = displayId
        if (targetDisplayId <= 0) return false

        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setClassName(packageName, "com.autonavi.map.activity.SplashActivity")
            }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

        if (isShizukuReady()) {
            val comp = launchIntent.component?.flattenToShortString()
                ?: "$packageName/com.autonavi.map.activity.SplashActivity"
            if (launchViaShizukuShell(comp, targetDisplayId)) return true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val options = ActivityOptions.makeBasic().apply {
                setLaunchDisplayId(targetDisplayId)
            }
            return try {
                context.startActivity(launchIntent, options.toBundle())
                true
            } catch (_: Throwable) {
                false
            }
        }
        return false
    }

    private fun launchViaShizukuShell(component: String, targetDisplayId: Int): Boolean {
        if (!isShizukuReady()) return false
        val cmd = arrayOf(
            "am", "start",
            "--display", targetDisplayId.toString(),
            "--activity-multiple-task",
            "-n", component
        )
        return runShizukuCmd(cmd)
    }

    fun release() {
        val vd = virtualDisplay ?: return
        val id = vd.display?.displayId ?: -1
        virtualDisplay = null
        if (id > 0 && isShizukuReady()) {
            Thread {
                // Stop Amap before releasing the VirtualDisplay so Android does not
                // reparent its task back onto the phone's main display.
                runShizukuCmd(arrayOf("am", "force-stop", "com.autonavi.minimap"))
                runCatching { vd.release() }
            }.start()
        } else {
            runCatching { vd.release() }
        }
    }
}
