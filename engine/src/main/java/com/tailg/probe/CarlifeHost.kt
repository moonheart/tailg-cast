package com.tailg.probe

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Multi-vendor local CarLife host discovery & no-root launcher
 * (adapted from CarWithin's LocalCarLifeHost).
 */
enum class CarlifeHost(val title: String, val packageName: String) {
    OPPO("OPPO Car+", "com.oplus.ocar"),
    XIAOMI("小米 CarWith", "com.miui.carlink"),
    VIVO_JOVI("vivo Jovi InCar", "com.vivo.carlauncher"),
    BAIDU_CARLIFE("百度 CarLife+", "com.baidu.carlife");

    fun launch(ctx: Context): Pair<Boolean, String> {
        fun prepareFlags(intent: Intent): Intent {
            if (ctx !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return intent
        }

        fun open(intent: Intent?): Boolean =
            intent != null && runCatching { ctx.startActivity(prepareFlags(intent)) }.isSuccess

        fun action(name: String): Boolean = open(Intent(name).setPackage(packageName))
        fun component(name: String): Boolean = open(Intent().setComponent(ComponentName(packageName, name)))
        fun menu(): Boolean = open(ctx.packageManager.getLaunchIntentForPackage(packageName))

        return when (this) {
            OPPO -> {
                if (component("com.oplus.ocar.CarlifeActivity")) {
                    true to "已打开 OPPO Car+ CarLife 连接界面"
                } else if (menu()) {
                    true to "已打开 OPPO Car+，请进入 CarLife 连接界面"
                } else {
                    false to "请手动打开 OPPO Car+ 的 CarLife 连接界面"
                }
            }
            XIAOMI -> {
                if (action("miui.intent.action.UCAR_CONNECT_SETTINGS") || menu()) {
                    true to "已打开小米 CarWith，请连接蓝牙设备并进入百度 CarLife 无线连接"
                } else {
                    false to "请手动打开小米 CarWith 的百度 CarLife 无线连接"
                }
            }
            VIVO_JOVI -> {
                val opened = action("vivo.carlauncher.intent.action.CARLIFE_WLAN") ||
                    component("com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity") ||
                    action("vivo.carlauncher.intent.action.WIRELESS_CONNECT_GUIDE")
                if (opened) {
                    true to "已打开 vivo Jovi InCar，请连接蓝牙设备并点击「开始连接」"
                } else {
                    false to "请在 vivo 智能车载中手动打开无线连接"
                }
            }
            BAIDU_CARLIFE -> {
                if (component("com.baidu.carlife.CarlifeActivity") || menu()) {
                    true to "已打开百度 CarLife+，等待本机连接"
                } else {
                    false to "请手动打开百度 CarLife+，再返回本应用"
                }
            }
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        @JvmStatic
        fun installed(ctx: Context): List<CarlifeHost> = installed { name ->
            try {
                ctx.packageManager.getPackageInfo(name, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun installed(hasPackage: (String) -> Boolean): List<CarlifeHost> = entries.filter { host ->
            hasPackage(host.packageName) && (host != VIVO_JOVI || hasPackage("com.baidu.carlife.vivo"))
        }

        @JvmStatic
        fun resolve(preferred: CarlifeHost?, available: List<CarlifeHost>): CarlifeHost? =
            preferred?.takeIf { it in available } ?: available.firstOrNull()

        @JvmStatic
        fun launchBest(ctx: Context): Pair<Boolean, String> {
            val host = resolve(null, installed(ctx))
                ?: return false to "未检测到本机 CarLife 车联应用（OPPO Car+ / 小米 CarWith / vivo Jovi / 百度 CarLife+）"
            return host.launch(ctx)
        }
    }
}
