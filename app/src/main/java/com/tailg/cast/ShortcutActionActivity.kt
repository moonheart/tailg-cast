package com.tailg.cast

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.tailg.probe.Config
import com.tailg.probe.LogSink
import com.tailg.probe.NavFavorites
import com.tailg.probe.ProbeService
import com.tailg.probe.RootShell

/**
 * 桌面图标长按快捷方式的无界面入口：
 * - START_NAV：启动 ProbeService 并在就绪后开始投屏（若已开启自动导航会自动拉起路线并点「开始导航」）。
 * - STOP_NAV：停止投屏、退出当前地图并停止 ProbeService 后台服务。
 */
class ShortcutActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action
        val appCtx = applicationContext
        when (action) {
            ACTION_START_NAV -> handleStartNav(appCtx)
            ACTION_STOP_NAV -> handleStopNav(appCtx)
        }
        finish()
        overridePendingTransition(0, 0)
    }

    private fun handleStartNav(ctx: android.content.Context) {
        Toast.makeText(ctx, "正在启动投屏并开始导航…", Toast.LENGTH_SHORT).show()
        LogSink.line("NAV", "快捷方式触发：开始导航")
        NavAccessibility.autoEnableOnStart(ctx)
        val startIntent = Intent(ctx, ProbeService::class.java).setAction(ProbeService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(startIntent)
            } else {
                ctx.startService(startIntent)
            }
        } catch (t: Throwable) {
            LogSink.line("NAV", "快捷方式启动 ProbeService 失败: ${t.message}")
            Toast.makeText(ctx, "启动后台服务失败: ${t.message}", Toast.LENGTH_LONG).show()
            return
        }

        Thread({
            var started = false
            for (i in 0 until 20) {
                if (ProbeService.running) {
                    started = true
                    break
                }
                try {
                    Thread.sleep(150)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (started) {
                ProbeService.startCast(-1, null)
                LogSink.line("NAV", "快捷方式：已触发投屏与自动导航")
            } else {
                LogSink.line("NAV", "快捷方式：等待监听服务启动超时")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, "监听启动超时，请打开应用重试", Toast.LENGTH_LONG).show()
                }
            }
        }, "shortcut-start-nav").apply { isDaemon = true }.start()
    }

    private fun handleStopNav(ctx: android.content.Context) {
        Toast.makeText(ctx, "正在停止导航、投屏与后台服务…", Toast.LENGTH_SHORT).show()
        LogSink.line("NAV", "快捷方式触发：停止导航")
        val cfgPkg = try {
            ProbeService.cast?.appDisplayPkg()
                ?: Config.load(ctx).appDisplayPkg
        } catch (_: Throwable) {
            ""
        }
        val pkg = if (cfgPkg in MAP_PKGS) cfgPkg else NavFavorites.PKG_AMAP

        Thread({
            try {
                ProbeService.cast?.stop()
                LogSink.line("NAV", "快捷方式：已停止投屏")
            } catch (t: Throwable) {
                LogSink.line("NAV", "快捷方式停止投屏异常: ${t.message}")
            }
            try {
                val r = RootShell.run("am force-stop $pkg")
                LogSink.line("NAV", "快捷方式退出地图 $pkg: ok=${r.ok}")
            } catch (t: Throwable) {
                LogSink.line("NAV", "快捷方式退出地图异常: ${t.message}")
            }
            try {
                ctx.stopService(Intent(ctx, ProbeService::class.java).setAction(ProbeService.ACTION_STOP))
                LogSink.line("NAV", "快捷方式：已停止后台服务")
            } catch (t: Throwable) {
                LogSink.line("NAV", "快捷方式停止后台服务异常: ${t.message}")
            }
        }, "shortcut-stop-nav").apply { isDaemon = true }.start()
    }

    companion object {
        const val ACTION_START_NAV = "com.tailg.cast.action.START_NAV"
        const val ACTION_STOP_NAV = "com.tailg.cast.action.STOP_NAV"
        private val MAP_PKGS = setOf(NavFavorites.PKG_AMAP, NavFavorites.PKG_BAIDU)
    }
}
