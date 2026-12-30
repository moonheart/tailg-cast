package com.tailg.cast.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tailg.cast.NavAccessibility
import com.tailg.cast.PrivKitBridge
import com.tailg.cast.R
import com.tailg.probe.NavFavorites

@Composable
fun SettingsPage(
    snap: AppSnapshot,
    onSave: (String, String) -> Unit,
    onCloudToken: (String) -> Unit,
    onClearCloudToken: () -> Unit,
    onLogin: () -> Unit,
    onOpenCarPair: () -> Unit,
    onOpenNav: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenCar: () -> Unit,
    onOpenPermissions: () -> Unit,
    onShareLog: () -> Unit,
) {
    val cfg = snap.cfg
    var token by remember { mutableStateOf("") }
    var nickname by remember(cfg.nickname) { mutableStateOf(cfg.nickname) }
    var tuc by remember(cfg.tuc) { mutableStateOf(cfg.tuc) }
    var mac by remember(cfg.mac) { mutableStateOf(cfg.mac) }
    var showCloudDetail by remember { mutableStateOf(false) }
    var showIdentity by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    val ctx = LocalContext.current
    val appVersion = remember(ctx) {
        runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "0.4.0"
    }
    val favCount = remember { NavFavorites.list(ctx).size }
    val accessibilityOn by NavAccessibility.enabled.collectAsState()
    val privConnected by PrivKitBridge.connected.collectAsState()
    LaunchedEffect(Unit) {
        NavAccessibility.isEnabled(ctx)
        PrivKitBridge.isConnected()
    }

    // 1. 台铃账号
    SectionCard(
        title = "台铃账号",
        icon = Icons.Filled.Lock,
        helpText = "登录后可同步车辆状态、远控与历史骑行轨迹；未登录不影响车机投屏与蓝牙连接。",
    ) {
        val ageDays = if (cfg.cloudTokenAt > 0) {
            ((System.currentTimeMillis() - cfg.cloudTokenAt) / 86_400_000L).toInt()
        } else {
            -1
        }
        StatusLine(
            "账号状态",
            if (cfg.cloudTokenSet) "已登录" else "未登录",
            cfg.cloudTokenSet,
            warn = !cfg.cloudTokenSet,
        )
        if (ageDays >= 25) {
            Text(
                "登录凭证已使用 $ageDays 天，原厂接口约 30 天有效，建议重新登录。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (cfg.cloudTokenSet) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(
                    onClick = onLogin,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) { Text("切换 / 重登") }
                TextButton(
                    onClick = { confirmLogout = true },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) { Text("退出登录", color = MaterialTheme.colorScheme.error) }
            }
        } else {
            Button(
                onClick = onLogin,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) { Text("手机号登录", fontWeight = FontWeight.SemiBold) }
        }
        ActionRow(
            "账号与设备详情",
            if (cfg.cloudTokenAt > 0) {
                "登录于 ${formatTokenTime(cfg.cloudTokenAt)}"
            } else {
                "支持手动粘贴 token"
            },
        ) { showCloudDetail = true }
    }

    // 2. 车机与出行（合并原「我的车机」与单行「出行与导航」）
    SectionCard(
        title = "车机与出行",
        iconPainter = painterResource(R.drawable.ic_nav_scooter),
        helpText = "车机热点名和蓝牙名相同，通常以 TL_ 开头。扫码或填写保存后，连接时系统会弹窗确认，点允许即可。",
    ) {
        ActionRow(
            title = "车机 Wi-Fi / 蓝牙配对",
            subtitle = if (cfg.carSsid.isNotBlank()) "已保存：${cfg.carSsid}" else "扫码或输入车机热点",
            badge = when {
                snap.wifiConnected || snap.bleConnected -> "已连接"
                cfg.carSsid.isNotBlank() -> "已配对"
                else -> "去配对"
            },
            badgeTone = when {
                snap.wifiConnected || snap.bleConnected -> PillTone.Ok
                cfg.carSsid.isNotBlank() -> PillTone.Neutral
                else -> PillTone.Warn
            },
        ) { onOpenCarPair() }
        ActionRow(
            title = "常用目的地",
            subtitle = "已存 $favCount 个 · ${if (accessibilityOn) "自动开始导航已开启" else "手动点击开始导航"}",
            iconPainter = painterResource(R.drawable.ic_ctrl_navigation),
            badge = if (accessibilityOn) "全自动" else null,
            badgeTone = PillTone.Ok,
        ) { onOpenNav() }
        ActionRow(
            title = "仪表主题与壁纸",
            subtitle = "更换仪表盘皮肤",
            iconPainter = painterResource(R.drawable.ic_ctrl_theme),
        ) { onOpenTheme() }
        ActionRow(
            title = "仪表控制",
            subtitle = "实时车况、日夜模式、结束导航",
            icon = Icons.Filled.Build,
        ) { onOpenCar() }
    }

    // 3. 系统与权限（合并原单行「授权与权限」与「通用与关于」）
    val permsReady = privConnected && snap.permissionsOk
    SectionCard(
        title = "系统与权限",
        iconPainter = painterResource(R.drawable.ic_ctrl_shield),
    ) {
        ActionRow(
            title = "授权与权限中心",
            subtitle = PrivKitBridge.statusSummary() + if (snap.permissionsOk) " · 基础权限完整" else " · 有基础权限未授予",
            badge = if (permsReady) "已就绪" else "待配置",
            badgeTone = if (permsReady) PillTone.Ok else PillTone.Warn,
        ) { onOpenPermissions() }
        ActionRow(
            title = "设备身份",
            subtitle = cfg.nickname.ifBlank { "未设置" },
        ) { showIdentity = true }
        ActionRow(
            title = "运行日志",
            subtitle = "导出与分享最近会话日志",
        ) { showLogs = true }
        ActionRow(
            title = "关于与免责声明",
            subtitle = "王者骑行助手 v$appVersion · 非官方开源工具",
            icon = Icons.Filled.Info,
        ) { showAbout = true }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("确认退出登录？") },
            text = {
                Text(
                    "退出后将清除本机保存的云端登录凭证，车机投屏与蓝牙连接不受影响。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLogout = false
                        onClearCloudToken()
                    },
                ) { Text("退出登录", color = MaterialTheme.colorScheme.error) }
            },
        )
    }

    if (showCloudDetail) {
        DetailDialog("云端 token", onClose = { showCloudDetail = false }) {
            InfoLine("状态", if (cfg.cloudTokenSet) "已配置" else "未配置")
            InfoLine("登录时间", formatTokenTime(cfg.cloudTokenAt))
            InfoLine("上次检查", formatTokenTime(cfg.cloudTokenCheckedAt))
            InfoLine("车机 IMEI", cfg.carImei.ifBlank { "刷新车辆状态后自动带出" }, copyable = true)
            Text(
                "手动粘贴 token（兜底）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingField(
                "Authorization token",
                token,
                { token = it },
                if (cfg.cloudTokenSet) "已配置；留空不改" else "粘贴 token",
                password = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        if (token.isNotBlank()) {
                            onCloudToken(token.trim())
                            token = ""
                        }
                    },
                    enabled = token.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) { Text("保存 token") }
                TextButton(
                    onClick = {
                        showCloudDetail = false
                        confirmLogout = true
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) { Text("退出登录", color = MaterialTheme.colorScheme.error) }
            }
            EmptyHint("云端 v1 token 没有 refresh 接口；App 每 7 天检查一次，只能提前发现过期，不能保证续期。")
        }
    }

    if (showIdentity) {
        DetailDialog("身份", onClose = { showIdentity = false }) {
            InfoLine("当前昵称", cfg.nickname.ifBlank { "—" })
            InfoLine("当前 TUC", cfg.tuc.ifBlank { "—" }, copyable = true)
            SettingField("昵称", nickname, { nickname = it }, "TL-PROBE")
            SettingField("TUC", tuc, { tuc = it }, "至少 16 字符")
            SettingField("MAC", mac, { mac = it }, "AA:BB:CC:DD:EE:FF")
            Button(
                onClick = {
                    onSave("nickname", nickname.trim())
                    onSave("tuc", tuc.trim())
                    onSave("mac", mac.trim())
                    Toast.makeText(ctx, "身份已保存，改完请重启监听", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) { Text("保存身份") }
            EmptyHint("车机按这些字段认手机；改完要重启监听。")
        }
    }

    if (showLogs) {
        var rawCap by remember(cfg.rawCapture) { mutableStateOf(cfg.rawCapture) }
        DetailDialog("运行日志", onClose = { showLogs = false }) {
            Text(
                "目录：Android/data/com.tailg.cast/files/sessions\n开启原始抓包后，Wi-Fi (17818/19000) 与蓝牙 BLE 的完整收发原始字节将全部落盘到 raw_packets.log。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = {
                    val next = !rawCap
                    rawCap = next
                    com.tailg.probe.LogSink.rawCapture = next
                    onSave("rawCapture", if (next) "1" else "0")
                    Toast.makeText(
                        ctx,
                        if (next) "已开启 Wi-Fi & 蓝牙原始抓包 (raw_packets.log)" else "已关闭原始抓包",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                Text(if (rawCap) "原始抓包：已开启（点击关闭）" else "原始抓包：已关闭（点击开启）")
            }
            Button(
                onClick = onShareLog,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) { Text("分享最近日志") }
        }
    }

    if (showAbout) {
        DetailDialog("关于与免责声明", onClose = { showAbout = false }) {
            InfoLine("应用名称", "王者骑行助手（非官方第三方工具）")
            InfoLine("版本", appVersion)
            InfoLine("协议", "17818 / 15456 / 15457 / 18888 / 19000")
            InfoLine("构建", "Kotlin 2.4 · Compose · AGP 8.13")
            InfoLine("GitHub", "moonheart/tailg-cast")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = { openUrl(ctx, GITHUB_REPO_URL) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("开源仓库")
                }
                OutlinedButton(
                    onClick = { openUrl(ctx, GITHUB_ISSUES_URL) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("问题反馈")
                }
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "免责声明",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "1. 非官方声明：本应用为个人开源的第三方骑行与车机投屏辅助工具，与台铃科技（TAILG）、高德地图、百度地图等任何厂商均无隶属、合作或官方授权关系。\n\n" +
                            "2. 安全驾驶提示：骑行途中请严格遵守交通法规，切勿在行驶过程中操作手机或分心观看屏幕；导航路线与车况数据仅供参考。\n\n" +
                            "3. 接口与风险说明：车机通信协议与云端接口并非公开稳定 API，原厂固件或服务端升级后可能随时失效；登录凭证仅保存在本机应用私有目录，使用本软件产生的一切风险由使用者自行承担。\n\n" +
                            "4. 使用范围：本项目仅供个人学习、研究与自用交流，严禁用于商业用途或任何违法违规行为。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private const val GITHUB_REPO_URL = "https://github.com/moonheart/tailg-cast"
private const val GITHUB_ISSUES_URL = "https://github.com/moonheart/tailg-cast/issues"

private fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Throwable) {
        Toast.makeText(ctx, "无法打开链接：$url", Toast.LENGTH_SHORT).show()
    }
}

private fun formatTokenTime(ts: Long): String {
    if (ts <= 0) return "未知"
    return java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(ts))
}
