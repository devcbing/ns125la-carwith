package com.ns125la.carwith.display

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.lang.reflect.Method
import java.util.concurrent.Executors

/**
 * Creates and dynamically resizes a VirtualDisplay backed by the MediaCodec input Surface,
 * and launches Amap directly onto that display ID via Shizuku / ActivityOptions.
 */
class VirtualDisplayManager(private val context: Context) {

    var onLog: ((String) -> Unit)? = null

    private var virtualDisplay: VirtualDisplay? = null
    private var shizukuDisplayManager: Any? = null
    private var shizukuDisplayCallback: Any? = null
    private var shizukuDisplayId: Int = -1
    private val inputExecutor = Executors.newSingleThreadExecutor()
    private var cachedInputManager: Any? = null
    private var cachedInjectMethod: Method? = null
    private var cachedSetDisplayIdMethod: Method? = null
    private var directInputUnavailable = false
    private var cachedPowerManager: Any? = null
    private var cachedUserActivityMethod: Method? = null
    private var powerKeepAliveUnavailable = false

    val displayId: Int
        get() = if (shizukuDisplayId > 0) shizukuDisplayId else (virtualDisplay?.display?.displayId ?: -1)

    fun createDisplay(width: Int, height: Int, dpi: Int = 160, surface: Surface): Int {
        release(blocking = true)

        // Prefer creating an ALWAYS_UNLOCKED + OWN_DISPLAY_GROUP + TRUSTED VirtualDisplay
        // via Shizuku's IDisplayManager so locking the phone screen never pauses Amap.
        if (isShizukuReady() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val privId = createPrivilegedDisplayViaShizuku(width, height, dpi, surface)
            if (privId > 0) {
                applyOrientationLockAsync(privId)
                return privId
            }
        }

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        // Request WMS to destroy virtual display content on removal/process death so Amap
        // never gets reparented onto the phone's main screen if the app is killed or uninstalled.
        virtualDisplay = try {
            dm.createVirtualDisplay(
                "NS125LA-CastDisplay",
                width,
                height,
                dpi,
                surface,
                baseFlags or VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
            )
        } catch (_: SecurityException) {
            dm.createVirtualDisplay(
                "NS125LA-CastDisplay",
                width,
                height,
                dpi,
                surface,
                baseFlags
            )
        }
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
        if (shizukuDisplayId > 0 && shizukuDisplayManager != null && shizukuDisplayCallback != null) {
            val ok = resizePrivilegedDisplayViaShizuku(width, height, dpi, surface)
            if (ok) {
                if (isShizukuReady()) {
                    applyOrientationLockAsync(shizukuDisplayId)
                }
                return shizukuDisplayId
            }
        }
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

    private fun createPrivilegedDisplayViaShizuku(
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface
    ): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
            }
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val rawBinder = getService.invoke(null, "display") as? IBinder ?: return -1
            val wrapped = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.hardware.display.IDisplayManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val idm = asInterface.invoke(null, wrapped) ?: return -1

            // Build VirtualDisplayConfig with ALWAYS_UNLOCKED + OWN_DISPLAY_GROUP + TRUSTED
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                VIRTUAL_DISPLAY_FLAG_TRUSTED or
                VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP or
                VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED

            val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
            val builderCtor = builderClass.getConstructor(
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            val builder = builderCtor.newInstance("NS125LA-CastDisplay", width, height, dpi)
            builderClass.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
            builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
            val config = builderClass.getMethod("build").invoke(builder)

            // Create a dummy IVirtualDisplayCallback Binder stub
            val cbStubClass = Class.forName("android.hardware.display.IVirtualDisplayCallback\$Stub")
            val cbProxy = java.lang.reflect.Proxy.newProxyInstance(
                cbStubClass.classLoader,
                arrayOf(Class.forName("android.hardware.display.IVirtualDisplayCallback"))
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> android.os.Binder()
                    "toString" -> "NS125LA-VirtualDisplayCallback"
                    "hashCode" -> 0
                    "equals" -> false
                    else -> null
                }
            }
            // Prefer real Binder subclass of IVirtualDisplayCallback$Stub via anonymous Binder token if needed
            val realCallback = createVirtualDisplayCallbackBinder() ?: cbProxy

            val createMethod = idm.javaClass.methods.firstOrNull { m ->
                m.name == "createVirtualDisplay" &&
                    m.parameterTypes.isNotEmpty() &&
                    m.parameterTypes[0].name == "android.hardware.display.VirtualDisplayConfig"
            } ?: return -1

            val args = Array<Any?>(createMethod.parameterTypes.size) { idx ->
                val pt = createMethod.parameterTypes[idx]
                when {
                    pt.name == "android.hardware.display.VirtualDisplayConfig" -> config
                    pt.name == "android.hardware.display.IVirtualDisplayCallback" -> realCallback
                    pt == String::class.java -> "com.android.shell"
                    pt == Int::class.javaPrimitiveType -> -1
                    else -> null
                }
            }
            val newId = (createMethod.invoke(idm, *args) as? Int) ?: -1
            if (newId > 0) {
                shizukuDisplayManager = idm
                shizukuDisplayCallback = realCallback
                shizukuDisplayId = newId
                Log.i("VirtualDisplay", "Created privileged ALWAYS_UNLOCKED VirtualDisplay id=$newId")
                onLog?.invoke("已通过 Shizuku 创建特权虚拟屏 (id=$newId, ALWAYS_UNLOCKED)")
            } else {
                onLog?.invoke("Shizuku 特权虚拟屏返回无效 id=$newId，将降级为普通虚拟屏")
            }
            newId
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            Log.w("VirtualDisplay", "createPrivilegedDisplayViaShizuku failed, falling back", t)
            onLog?.invoke("Shizuku 特权虚拟屏创建失败，降级为普通虚拟屏: ${cause.javaClass.simpleName}: ${cause.message}")
            -1
        }
    }

    /**
     * Refreshes userActivity exclusively on the VirtualDisplay's own DisplayGroup via Shizuku
     * IPowerManager so OEM ROMs (e.g. Honor MagicOS) never auto-sleep the VirtualDisplay after
     * the phone's 30s/60s screen timeout, while letting the phone's main screen sleep normally.
     */
    fun keepVirtualDisplayAwake() {
        val id = displayId
        if (id <= 0 || !isShizukuReady() || powerKeepAliveUnavailable) return
        try {
            if (cachedPowerManager == null || cachedUserActivityMethod == null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
                }
                val smClass = Class.forName("android.os.ServiceManager")
                val getService = smClass.getMethod("getService", String::class.java)
                val rawBinder = getService.invoke(null, "power") as? IBinder ?: return
                val wrapped = ShizukuBinderWrapper(rawBinder)
                val stubClass = Class.forName("android.os.IPowerManager\$Stub")
                val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
                val pm = asInterface.invoke(null, wrapped) ?: return

                // Only use the 4-arg display-scoped overload: userActivity(int displayId, long time, int event, int flags)
                // so we never wake up the phone's main display.
                val method = pm.javaClass.methods.firstOrNull { m ->
                    m.name == "userActivity" &&
                        m.parameterTypes.size == 4 &&
                        m.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[1] == Long::class.javaPrimitiveType &&
                        m.parameterTypes[2] == Int::class.javaPrimitiveType &&
                        m.parameterTypes[3] == Int::class.javaPrimitiveType
                }
                if (method == null) {
                    powerKeepAliveUnavailable = true
                    return
                }
                cachedPowerManager = pm
                cachedUserActivityMethod = method
            }
            // USER_ACTIVITY_EVENT_OTHER = 0, USER_ACTIVITY_FLAG_NO_CHANGE_LIGHTS = 1
            cachedUserActivityMethod?.invoke(
                cachedPowerManager,
                id,
                android.os.SystemClock.uptimeMillis(),
                0,
                1
            )
        } catch (t: Throwable) {
            Log.w("VirtualDisplay", "keepVirtualDisplayAwake failed", t)
            powerKeepAliveUnavailable = true
        }
    }

    private fun createVirtualDisplayCallbackBinder(): Any? {
        return try {
            val cbInterface = Class.forName("android.hardware.display.IVirtualDisplayCallback")
            val descriptor = "android.hardware.display.IVirtualDisplayCallback"
            val binder = object : android.os.Binder() {
                override fun onTransact(
                    code: Int,
                    data: android.os.Parcel,
                    reply: android.os.Parcel?,
                    flags: Int
                ): Boolean {
                    if (code == INTERFACE_TRANSACTION) {
                        reply?.writeString(descriptor)
                        return true
                    }
                    return true
                }
            }
            // Wrap our local Binder as IVirtualDisplayCallback proxy
            java.lang.reflect.Proxy.newProxyInstance(
                cbInterface.classLoader,
                arrayOf(cbInterface)
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> binder
                    "toString" -> "NS125LA-VDCB"
                    "hashCode" -> binder.hashCode()
                    "equals" -> false
                    else -> null
                }
            }
        } catch (t: Throwable) {
            Log.w("VirtualDisplay", "createVirtualDisplayCallbackBinder failed", t)
            null
        }
    }

    private fun resizePrivilegedDisplayViaShizuku(
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface
    ): Boolean {
        val idm = shizukuDisplayManager ?: return false
        val cb = shizukuDisplayCallback ?: return false
        return try {
            val cbInterface = Class.forName("android.hardware.display.IVirtualDisplayCallback")
            val setSurface = idm.javaClass.getMethod("setVirtualDisplaySurface", cbInterface, Surface::class.java)
            setSurface.invoke(idm, cb, surface)
            val resize = idm.javaClass.getMethod(
                "resizeVirtualDisplay",
                cbInterface,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            resize.invoke(idm, cb, width, height, dpi)
            true
        } catch (t: Throwable) {
            Log.w("VirtualDisplay", "resizePrivilegedDisplayViaShizuku failed", t)
            false
        }
    }

    private fun applyOrientationLockAsync(targetDisplayId: Int) {
        Thread {
            runShizukuCmd(arrayOf("wm", "set-ignore-orientation-request", "-d", targetDisplayId.toString(), "true"))
            runShizukuCmd(arrayOf("wm", "fixed-to-user-rotation", "-d", targetDisplayId.toString(), "enabled"))
            runShizukuCmd(arrayOf("wm", "user-rotation", "-d", targetDisplayId.toString(), "lock", "0"))
            setDisplayImePolicy(targetDisplayId, 1) // DISPLAY_IME_POLICY_FALLBACK_DISPLAY
        }.start()
    }

    private fun setDisplayImePolicy(targetDisplayId: Int, policy: Int) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
            }
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val rawBinder = getService.invoke(null, "window") as? IBinder ?: return
            val wrapped = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.view.IWindowManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val wm = asInterface.invoke(null, wrapped) ?: return
            val method = wm.javaClass.getMethod(
                "setDisplayImePolicy",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            method.invoke(wm, targetDisplayId, policy)
        } catch (t: Throwable) {
            Log.w("VirtualDisplay", "setDisplayImePolicy failed", t)
        }
    }

    /**
     * Injects a real-time multi-touch MotionEvent (supports pinch-to-zoom, two-finger rotate/tilt,
     * smooth dragging, and long-press) directly into the VirtualDisplay via Shizuku IInputManager.
     * Returns false if direct injection is unavailable so caller can fall back to shell input.
     */
    fun injectMotionEvent(
        sourceEvent: MotionEvent,
        viewWidth: Float,
        viewHeight: Float,
        displayWidth: Int,
        displayHeight: Int
    ): Boolean {
        val id = displayId
        if (id <= 0 || !isShizukuReady() || directInputUnavailable) return false
        if (!ensureDirectInputReady()) return false
        if (viewWidth <= 0f || viewHeight <= 0f || displayWidth <= 0 || displayHeight <= 0) return false

        val pointerCount = sourceEvent.pointerCount
        if (pointerCount <= 0) return false

        val props = Array(pointerCount) { i ->
            MotionEvent.PointerProperties().also { sourceEvent.getPointerProperties(i, it) }
        }
        val coords = Array(pointerCount) { i ->
            MotionEvent.PointerCoords().also {
                sourceEvent.getPointerCoords(i, it)
                it.x = ((it.x / viewWidth) * displayWidth).coerceIn(0f, displayWidth.toFloat())
                it.y = ((it.y / viewHeight) * displayHeight).coerceIn(0f, displayHeight.toFloat())
                if (it.pressure <= 0f) it.pressure = 1f
                if (it.size <= 0f) it.size = 1f
            }
        }

        val mapped = MotionEvent.obtain(
            sourceEvent.downTime,
            sourceEvent.eventTime,
            sourceEvent.action,
            pointerCount,
            props,
            coords,
            sourceEvent.metaState,
            sourceEvent.buttonState,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )

        val isSingleFingerUp = sourceEvent.actionMasked == MotionEvent.ACTION_UP && pointerCount == 1
        inputExecutor.execute {
            try {
                if (isSingleFingerUp) {
                    // Wait briefly so the main display finishes its own ACTION_UP focus cycle;
                    // otherwise InputMethodManager rejects re-opening the IME on the virtual display.
                    Thread.sleep(45)
                }
                cachedSetDisplayIdMethod?.invoke(mapped, id)
                cachedInjectMethod?.invoke(cachedInputManager, mapped, 0)
            } catch (t: Throwable) {
                Log.w("VirtualDisplay", "Direct injectInputEvent failed", t)
                directInputUnavailable = true
            } finally {
                runCatching { mapped.recycle() }
            }
        }
        return true
    }

    private fun ensureDirectInputReady(): Boolean {
        if (cachedInputManager != null && cachedInjectMethod != null && cachedSetDisplayIdMethod != null) {
            return true
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
            }
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val rawBinder = getService.invoke(null, "input") as? IBinder ?: return false
            val wrapped = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val im = asInterface.invoke(null, wrapped) ?: return false
            val injectMethod = im.javaClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            val setDisplayId = MotionEvent::class.java.getMethod(
                "setDisplayId",
                Int::class.javaPrimitiveType
            )
            cachedInputManager = im
            cachedInjectMethod = injectMethod
            cachedSetDisplayIdMethod = setDisplayId
            true
        } catch (t: Throwable) {
            Log.w("VirtualDisplay", "ensureDirectInputReady failed", t)
            directInputUnavailable = true
            false
        }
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
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )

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
            "--activity-exclude-from-recents",
            "--activity-single-top",
            "-n", component
        )
        return runShizukuCmd(cmd)
    }

    fun release(blocking: Boolean = false) {
        val vd = virtualDisplay
        val idm = shizukuDisplayManager
        val cb = shizukuDisplayCallback
        val id = displayId
        virtualDisplay = null
        shizukuDisplayManager = null
        shizukuDisplayCallback = null
        shizukuDisplayId = -1
        if (vd == null && (idm == null || cb == null)) return

        val cleanup: () -> Unit = {
            if (id > 0 && isShizukuReady()) {
                // Stop Amap before releasing the VirtualDisplay so Android does not
                // reparent its task back onto the phone's main display.
                runShizukuCmd(arrayOf("am", "force-stop", "com.autonavi.minimap"))
            }
            if (idm != null && cb != null) {
                runCatching {
                    val cbInterface = Class.forName("android.hardware.display.IVirtualDisplayCallback")
                    val rel = idm.javaClass.getMethod("releaseVirtualDisplay", cbInterface)
                    rel.invoke(idm, cb)
                }
            }
            runCatching { vd?.release() }
            Unit
        }
        if (blocking) {
            cleanup()
        } else {
            Thread(cleanup, "VirtualDisplayRelease").start()
        }
    }

    companion object {
        // Hidden DisplayManager flags
        private const val VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 shl 10
        private const val VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED = 1 shl 12
    }
}
