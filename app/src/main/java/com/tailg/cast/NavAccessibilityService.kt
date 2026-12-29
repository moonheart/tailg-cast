package com.tailg.cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import com.tailg.probe.CastEngine
import com.tailg.probe.LogSink
import com.tailg.probe.NavAutoState
import com.tailg.probe.ProbeService
import com.tailg.probe.RootShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 只在 NavAutoState 的待点击窗口里工作：
 * 找高德摩托车路线页的「开始导航」，取它的屏幕坐标发真实点击。
 *
 * 不能用 ACTION_CLICK：高德这个按钮是 AJX 自绘控件，ACTION_CLICK 会返回
 * true 但页面不响应；必须注入真实触摸（虚拟屏走助手 injectTap，手机屏走
 * dispatchGesture / input tap）。
 *
 * 不点「同意」：第一次摩托车导航的隐私提示必须用户自己确认。
 */
class NavAccessibilityService : AccessibilityService() {

    private var lastConsentLog = 0L
    private var lastScan = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastArrivalDisplayId = -1
    private var arrivalNotified = false

    private val arrivalCheckRunnable = object : Runnable {
        override fun run() {
            try {
                checkArrivalOnce()
            } catch (t: Throwable) {
                LogSink.line("NAV", "到终点检查异常: ${t.message}")
            } finally {
                if (instance === this@NavAccessibilityService) {
                    mainHandler.postDelayed(this, ARRIVAL_CHECK_INTERVAL_MS)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            serviceInfo = serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        } catch (_: Throwable) {
        }
        startArrivalMonitor()
        LogSink.line("NAV", "无障碍服务已连接（已启动每分钟到终点检查）")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopArrivalMonitor()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopArrivalMonitor()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun startArrivalMonitor() {
        mainHandler.removeCallbacks(arrivalCheckRunnable)
        mainHandler.postDelayed(arrivalCheckRunnable, ARRIVAL_CHECK_INTERVAL_MS)
    }

    private fun stopArrivalMonitor() {
        mainHandler.removeCallbacks(arrivalCheckRunnable)
        resetArrivalState()
    }

    private fun resetArrivalState() {
        lastArrivalDisplayId = -1
        arrivalNotified = false
        _arrived.value = false
        _arrivalReason.value = ""
    }

    private fun checkArrivalOnce() {
        val engine = CastEngine.current()
        if (engine == null || !engine.isRunning) {
            if (lastArrivalDisplayId != -1 || arrivalNotified) resetArrivalState()
            return
        }
        val pkg = engine.appDisplayPkg()
        if (pkg !in MAP_PKGS) {
            if (lastArrivalDisplayId != -1 || arrivalNotified) resetArrivalState()
            return
        }
        val displayId = engine.displayId()
        if (displayId <= 0) return
        if (displayId != lastArrivalDisplayId) {
            resetArrivalState()
            lastArrivalDisplayId = displayId
        }
        if (arrivalNotified) return

        val texts = ArrayList<String>(64)
        val windows = collectWindows(displayId)
        for (w in windows) {
            try {
                val root = w.root ?: continue
                val rootPkg = root.packageName?.toString()
                if (!rootPkg.isNullOrEmpty() && rootPkg !in MAP_PKGS) continue
                collectVisibleTexts(root, 0, texts)
                if (texts.size >= MAX_COLLECT_NODES) break
            } catch (_: Throwable) {
            }
        }
        if (texts.isEmpty()) {
            LogSink.line("NAV", "到终点检查 display=$displayId 未获取到地图文本")
            return
        }
        val res = NavArrivalDetector.detect(texts)
        if (res.arrived) {
            arrivalNotified = true
            _arrived.value = true
            _arrivalReason.value = res.reason
            LogSink.line("NAV", "检测到已到达终点 display=$displayId reason=${res.reason}，自动停止投屏、退出地图并停止后台服务")
            notifyArrived(res.reason)
            stopCastAndExitMap(engine, pkg)
        } else {
            LogSink.line("NAV", "到终点检查 display=$displayId 仍在导航中（采样 ${texts.size} 条文本）")
        }
    }

    private fun stopCastAndExitMap(engine: CastEngine, pkg: String) {
        Thread({
            try {
                engine.stop()
                LogSink.line("NAV", "到达终点：已停止投屏")
            } catch (t: Throwable) {
                LogSink.line("NAV", "到达终点停止投屏异常: ${t.message}")
            }
            try {
                val r = RootShell.run("am force-stop $pkg")
                LogSink.line("NAV", "到达终点退出地图 $pkg: ok=${r.ok}")
            } catch (t: Throwable) {
                LogSink.line("NAV", "到达终点退出地图异常: ${t.message}")
            }
            try {
                val stopIntent = Intent(this, ProbeService::class.java)
                    .setAction(ProbeService.ACTION_STOP)
                stopService(stopIntent)
                LogSink.line("NAV", "到达终点：已停止后台服务")
            } catch (t: Throwable) {
                LogSink.line("NAV", "到达终点停止后台服务异常: ${t.message}")
            }
        }, "nav-arrival-stop").apply { isDaemon = true }.start()
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        depth: Int,
        out: MutableList<String>,
    ) {
        if (node == null || depth > 50 || out.size >= MAX_COLLECT_NODES) return
        if (node.isVisibleToUser) {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) out.add(text)
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc != text && out.size < MAX_COLLECT_NODES) {
                out.add(desc)
            }
        }
        for (i in 0 until node.childCount) {
            if (out.size >= MAX_COLLECT_NODES) return
            val child = node.getChild(i) ?: continue
            collectVisibleTexts(child, depth + 1, out)
        }
    }

    private fun notifyArrived(reason: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(
                    ARRIVAL_CHANNEL_ID,
                    "导航到达提醒",
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
                nm.createNotificationChannel(ch)
            }
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            val contentIntent = PendingIntent.getActivity(this, 2, launchIntent, piFlags)
            val n = NotificationCompat.Builder(this, ARRIVAL_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("已到达终点")
                .setContentText("已自动停止投屏、退出地图并停止后台服务（$reason）")
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()
            nm.notify(ARRIVAL_NOTIF_ID, n)
        } catch (t: Throwable) {
            LogSink.line("NAV", "发送到达通知失败: ${t.message}")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!NavAutoState.armed()) return
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrEmpty() && pkg !in MAP_PKGS) return
        clickStartIfPresent()
    }

    override fun onInterrupt() {
    }

    private fun clickStartIfPresent() {
        if (!NavAutoState.armed()) return
        val now = System.currentTimeMillis()
        if (now - lastScan < 250) return
        lastScan = now
        val windows = collectWindows(NavAutoState.targetDisplay())
        for (w in windows) {
            try {
                val root = w.root ?: continue
                val rootPkg = root.packageName?.toString()
                if (!rootPkg.isNullOrEmpty() && rootPkg !in MAP_PKGS) continue
                if (hasConsent(root)) {
                    if (now - lastConsentLog > 10000) {
                        lastConsentLog = now
                        LogSink.line("NAV", "等待用户同意摩托车导航提示（不自动点同意）")
                    }
                    return
                }
                val node = findStart(root, 0) ?: continue
                val target = clickableTarget(node) ?: continue
                val rect = Rect()
                target.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= 0) continue
                if (!NavAutoState.allowClick()) return
                val cx = rect.centerX()
                val cy = rect.centerY()
                val ok = tap(w.displayId, cx, cy)
                LogSink.line(
                    "NAV",
                    "点击开始导航 display=${w.displayId} at ($cx,$cy) ok=$ok",
                )
                return
            } catch (_: Throwable) {
            }
        }
    }

    /** 真实触摸：虚拟屏优先用投屏助手，手机屏用无障碍手势。 */
    private fun tap(displayId: Int, x: Int, y: Int): Boolean {
        if (displayId > 0) {
            val engine = CastEngine.current()
            if (engine != null) {
                engine.injectTapOn(displayId, x, y)
                return true
            }
            val r = RootShell.run("input -d $displayId tap $x $y")
            if (r.ok) return true
        }
        if (displayId == 0) {
            try {
                val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
                    .build()
                if (dispatchGesture(gesture, null, null)) return true
            } catch (_: Throwable) {
            }
            return RootShell.run("input tap $x $y").ok
        }
        return false
    }

    private fun collectWindows(targetDisplay: Int): List<AccessibilityWindowInfo> {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val all = getWindowsOnAllDisplays()
                val out = ArrayList<AccessibilityWindowInfo>()
                for (i in 0 until all.size()) {
                    val displayId = all.keyAt(i)
                    if (targetDisplay > 0 && displayId != targetDisplay) continue
                    all.valueAt(i)?.let { out.addAll(it) }
                }
                return out
            } catch (_: Throwable) {
            }
        }
        return try {
            getWindows().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun findStart(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 60) return null
        if (node.isVisibleToUser) {
            val text = node.text?.toString()?.trim()
            val desc = node.contentDescription?.toString()?.trim()
            if (desc in START_LABELS || text in START_LABELS) return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findStart(child, depth + 1)
            if (found != null) return found
        }
        return null
    }

    /** 从文字节点往上找真正可点击的父容器（AJX 按钮通常在外层）。 */
    private fun clickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur.isClickable && cur.isVisibleToUser) return cur
            cur = cur.parent
            depth++
        }
        return if (node.isVisibleToUser) node else null
    }

    private fun hasConsent(root: AccessibilityNodeInfo): Boolean {
        return findConsent(root, 0)
    }

    private fun findConsent(node: AccessibilityNodeInfo?, depth: Int): Boolean {
        if (node == null || depth > 40) return false
        if (node.isVisibleToUser) {
            val text = node.text?.toString()
            val rid = node.viewIdResourceName
            if (text != null && text.contains("摩托车导航使用提示")) return true
            if (rid != null && rid.endsWith("navi_agreement_agree_btn")) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (findConsent(child, depth + 1)) return true
        }
        return false
    }

    companion object {
        private val MAP_PKGS = setOf("com.autonavi.minimap", "com.baidu.BaiduMap")
        private val START_LABELS = setOf("开始导航", "开始骑行")
        const val ARRIVAL_CHECK_INTERVAL_MS = 60_000L
        private const val MAX_COLLECT_NODES = 200
        private const val ARRIVAL_CHANNEL_ID = "nav_arrival"
        private const val ARRIVAL_NOTIF_ID = 47020

        private val _arrived = MutableStateFlow(false)
        val arrived: StateFlow<Boolean> = _arrived.asStateFlow()

        private val _arrivalReason = MutableStateFlow("")
        val arrivalReason: StateFlow<String> = _arrivalReason.asStateFlow()

        @Volatile
        var instance: NavAccessibilityService? = null
            private set
    }
}
