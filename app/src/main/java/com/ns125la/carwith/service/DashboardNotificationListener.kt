package com.ns125la.carwith.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.ns125la.carwith.config.AppPrefs
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Listens for WeChat messages and incoming phone calls via Android's NotificationListenerService
 * and forwards them to CastingForegroundService -> NS125LA dashboard (0x00020420).
 */
class DashboardNotificationListener : NotificationListenerService() {

    private lateinit var prefs: AppPrefs
    // Matches OEM TimeUtils.formatTime(long): "yyyy-MM-dd HH:mm:ss"
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val iconCache = ConcurrentHashMap<String, ByteArray>()

    @Volatile
    private var lastSignature: String = ""

    @Volatile
    private var lastSentAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val notification = sbn.notification ?: return

        // Skip group summary placeholders
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        val isCall = isIncomingCallNotification(pkg, notification, rawTitle, rawText)
        val isWechat = pkg == PKG_WECHAT && !isCall

        if (isCall) {
            if (!prefs.pushCallNotify) return
            handleIncomingCall(pkg, rawTitle, rawText)
        } else if (isWechat) {
            if (!prefs.pushWechatNotify) return
            handleWechatMessage(pkg, notification, rawTitle, rawText)
        }
    }

    private fun handleIncomingCall(pkg: String, rawTitle: String, rawText: String) {
        // Ignore ongoing active-call timer updates like "00:12" or "正在通话"
        if (rawText.matches(Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$"))) return
        if (rawText.contains("正在通话") || rawText.contains("通话中") || rawText.contains("保持通话")) return

        val title = rawTitle.ifBlank { "未知来电" }
        val content = rawText.ifBlank { "正在来电" }
        val appName = if (pkg == PKG_WECHAT) "微信通话" else "来电提醒"

        // Deduplicate incoming call ringing updates for 5s per caller
        if (isDuplicate("$appName|$title", CALL_DEDUP_MS)) return

        val icon = loadAppIconPng(pkg)
        NotificationBridge.dispatch(
            NotificationPayload(
                appName = appName,
                title = title.take(MAX_TITLE_LEN),
                content = content.take(MAX_CONTENT_LEN),
                dateTime = timeFormat.format(Date()),
                iconPngBytes = icon
            )
        )
    }

    private fun handleWechatMessage(
        pkg: String,
        notification: Notification,
        rawTitle: String,
        rawText: String
    ) {
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if (rawTitle.isBlank() && rawText.isBlank()) return

        // Filter noisy background/service status notifications from WeChat
        val combined = "$rawTitle $rawText"
        if (WECHAT_IGNORE_KEYWORDS.any { combined.contains(it) }) return

        val title = rawTitle.ifBlank { "微信消息" }
        val content = rawText.ifBlank { "收到一条新消息" }

        if (isDuplicate("微信|$title|$content", MSG_DEDUP_MS)) return

        val icon = loadAppIconPng(pkg)
        NotificationBridge.dispatch(
            NotificationPayload(
                appName = "微信",
                title = title.take(MAX_TITLE_LEN),
                content = content.take(MAX_CONTENT_LEN),
                dateTime = timeFormat.format(Date()),
                iconPngBytes = icon
            )
        )
    }

    private fun isIncomingCallNotification(
        pkg: String,
        notification: Notification,
        title: String,
        text: String
    ): Boolean {
        if (pkg == PKG_WECHAT) {
            val combined = "$title $text"
            return combined.contains("邀请你语音通话") ||
                combined.contains("邀请你视频通话") ||
                combined.contains("语音通话") ||
                combined.contains("视频通话")
        }
        if (notification.category == Notification.CATEGORY_CALL) return true
        return pkg in CALL_PACKAGES
    }

    private fun isDuplicate(signature: String, windowMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (signature == lastSignature && now - lastSentAtMs < windowMs) {
            return true
        }
        lastSignature = signature
        lastSentAtMs = now
        return false
    }

    private fun loadAppIconPng(pkg: String): ByteArray? {
        iconCache[pkg]?.let { return it }
        return runCatching {
            val drawable = packageManager.getApplicationIcon(pkg)
            val bitmap = drawableToScaledBitmap(drawable, ICON_SIZE_PX)
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 90, baos)
            val bytes = baos.toByteArray()
            if (bytes.isNotEmpty() && bytes.size <= MAX_ICON_BYTES) {
                iconCache[pkg] = bytes
                bytes
            } else {
                null
            }
        }.onFailure {
            Log.w(TAG, "Failed to load icon for $pkg", it)
        }.getOrNull()
    }

    private fun drawableToScaledBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }

    data class NotificationPayload(
        val appName: String,
        val title: String,
        val content: String,
        val dateTime: String,
        val iconPngBytes: ByteArray?
    )

    object NotificationBridge {
        @Volatile
        private var handler: ((NotificationPayload) -> Unit)? = null

        fun register(callback: (NotificationPayload) -> Unit) {
            handler = callback
        }

        fun unregister() {
            handler = null
        }

        fun dispatch(payload: NotificationPayload) {
            handler?.invoke(payload)
        }
    }

    companion object {
        private const val TAG = "DashboardNotifyListener"
        private const val PKG_WECHAT = "com.tencent.mm"
        private const val ICON_SIZE_PX = 48
        private const val MAX_ICON_BYTES = 16 * 1024
        private const val MAX_TITLE_LEN = 32
        private const val MAX_CONTENT_LEN = 120
        private const val MSG_DEDUP_MS = 2_000L
        private const val CALL_DEDUP_MS = 5_000L

        private val CALL_PACKAGES = setOf(
            "com.android.incallui",
            "com.android.server.telecom",
            "com.android.phone",
            "com.miui.voip",
            "com.google.android.dialer"
        )

        private val WECHAT_IGNORE_KEYWORDS = listOf(
            "微信正在运行",
            "正在后台运行",
            "已在电脑登录",
            "桌面端微信已登录",
            "正在使用麦克风",
            "正在录音"
        )

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val expected = ComponentName(context, DashboardNotificationListener::class.java).flattenToString()
            return flat.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
