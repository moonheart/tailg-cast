package com.tailg.cast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tailg.cast.NavAccessibility
import com.tailg.cast.PrivKitBridge
import com.tailg.cast.R
import com.tailg.cast.ui.theme.TailgTheme
import com.tailg.probe.NavFavorites
import kotlinx.coroutines.delay
import java.util.Locale

private val HEIGHT_PRESETS = listOf(600, 560, 520, 480, 432, 384)
private val BITRATE_OPTIONS = listOf(
    "1.5M" to 1_500_000,
    "2M" to 2_000_000,
    "3M" to 3_000_000,
    "4M" to 4_000_000,
    "6M" to 6_000_000,
    "8M" to 8_000_000,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastPage(
    snap: AppSnapshot,
    mapProvider: String,
    onSwitchMap: (String) -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onStartCast: () -> Unit,
    onStartServiceAndCast: () -> Unit,
    onStopCast: () -> Unit,
    onCastMode: (CastMode) -> Unit,
    onApplyQuality: (height: Int, bitrate: Int, fps: Int) -> Unit,
    onPreview: () -> Unit,
    onOpenNav: () -> Unit,
    onOpenCarPair: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val ctx = LocalContext.current
    val cfg = snap.cfg
    val sem = TailgTheme.colors
    val latestCasting by rememberUpdatedState(snap.casting)
    val latestBytes by rememberUpdatedState(snap.bytes)
    var bitrateSamples by remember { mutableStateOf(emptyList<Pair<Long, Long>>()) }
    var bitrateKbps by remember { mutableStateOf(0L) }
    var showQuality by remember { mutableStateOf(false) }
    var previewZoom by remember { mutableStateOf(1f) }
    var previewPanX by remember { mutableStateOf(0.5f) }

    var favorites by remember { mutableStateOf(NavFavorites.list(ctx)) }
    var activeFavId by remember { mutableStateOf(NavFavorites.activeId(ctx)) }
    var navAuto by remember { mutableStateOf(NavFavorites.isAutoStart(ctx)) }
    var scheduleEnabled by remember { mutableStateOf(NavFavorites.isScheduleEnabled(ctx)) }
    var timeRules by remember { mutableStateOf(NavFavorites.listRules(ctx)) }
    var nowMinute by remember { mutableStateOf(NavFavorites.currentMinuteOfDay()) }
    val accessibilityOn by NavAccessibility.enabled.collectAsState()
    val privConnected by PrivKitBridge.connected.collectAsState()
    val privStartupDone by PrivKitBridge.startupDone.collectAsState()

    LaunchedEffect(Unit) {
        favorites = NavFavorites.list(ctx)
        activeFavId = NavFavorites.activeId(ctx)
        navAuto = NavFavorites.isAutoStart(ctx)
        scheduleEnabled = NavFavorites.isScheduleEnabled(ctx)
        timeRules = NavFavorites.listRules(ctx)
        nowMinute = NavFavorites.currentMinuteOfDay()
        NavAccessibility.isEnabled(ctx)
    }

    LaunchedEffect(scheduleEnabled) {
        while (scheduleEnabled) {
            nowMinute = NavFavorites.currentMinuteOfDay()
            delay(30_000)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            if (!latestCasting) {
                bitrateSamples = emptyList()
                bitrateKbps = 0
                continue
            }
            val now = System.currentTimeMillis()
            var samples = bitrateSamples
            if (samples.isNotEmpty() && latestBytes < samples.last().second) {
                samples = emptyList()
            }
            samples = (samples + (now to latestBytes))
                .filter { now - it.first <= 3000 }
            bitrateSamples = samples
            if (samples.size >= 2) {
                val dt = (samples.last().first - samples.first().first).coerceAtLeast(1)
                bitrateKbps = ((samples.last().second - samples.first().second)
                    .coerceAtLeast(0) * 8) / dt
            } else {
                bitrateKbps = 0
            }
        }
    }

    // 特权服务启动时要等自动连接流程跑完；再连续断开 2 秒才提示，避免刚启动闪一下警告。
    var privMissing by remember { mutableStateOf(false) }
    LaunchedEffect(privConnected, privStartupDone) {
        if (privConnected || !privStartupDone) {
            privMissing = false
        } else {
            delay(2_000)
            privMissing = !privConnected
        }
    }
    val basicMissing = !snap.permissionsOk
    if (privMissing || basicMissing) {
        val missingText = listOfNotNull(
            if (privMissing) "特权运行环境" else null,
            if (basicMissing) "蓝牙/Wi-Fi/通知权限" else null,
        ).joinToString("、")
        Surface(
            onClick = onOpenPermissions,
            shape = RoundedCornerShape(16.dp),
            color = sem.warnContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Filled.Notifications,
                    contentDescription = null,
                    tint = sem.warnText,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "有授权尚未就绪，点击前往配置",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "缺少：$missingText",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (snap.casting) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChipRow(
                    options = listOf("1x 全览", "1.6x 放大"),
                    selected = if (previewZoom > 1.05f) "1.6x 放大" else "1x 全览",
                ) { picked ->
                    previewZoom = if (picked == "1.6x 放大") 1.6f else 1f
                }
                if (previewZoom > 1.05f) {
                    ChipRow(
                        options = listOf("左", "中", "右"),
                        selected = when {
                            previewPanX < 0.25f -> "左"
                            previewPanX > 0.75f -> "右"
                            else -> "中"
                        },
                    ) { picked ->
                        previewPanX = when (picked) {
                            "左" -> 0f
                            "右" -> 1f
                            else -> 0.5f
                        }
                    }
                }
            }
            EmbeddedMirrorPreview(
                dispW = cfg.width,
                dispH = cfg.height,
                contentTop = if (cfg.carlifeMode) 0 else cfg.safeTop,
                contentH = if (cfg.carlifeMode) cfg.height else cfg.contentHeight,
                zoom = previewZoom,
                panX = previewPanX,
                showBadge = false,
            )
        }
    }

    // 1. 骑行投屏主控台（Gradient Hero Card）
    val heroColors = when {
        snap.casting -> listOf(Color(0xFF0F766E), Color(0xFF0EA5E9))
        snap.serviceRunning -> listOf(Color(0xFF1D4ED8), Color(0xFF0284C7))
        else -> listOf(Color(0xFF1E3A8A), Color(0xFF2563EB))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(heroColors))
            .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        when {
                            snap.casting -> "正在投屏到仪表"
                            snap.serviceRunning -> "车机连接已就绪"
                            else -> "准备出发"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = Color.White,
                    )
                    Text(
                        when {
                            snap.casting && cfg.carlifeMode -> "CarLife 车联 · ${cfg.fps} fps"
                            snap.casting -> "${NavFavorites.shortLabelFor(mapProvider)}导航 · ${cfg.width}×${cfg.contentHeight} · ${cfg.fps} fps"
                            snap.serviceRunning -> "车机已就绪，可随时开始投屏"
                            else -> "将${NavFavorites.shortLabelFor(mapProvider)}导航投射到车机仪表"
                        },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.White.copy(alpha = 0.18f),
                ) {
                    Text(
                        when {
                            snap.casting -> "投屏中"
                            snap.serviceRunning -> "待投屏"
                            else -> "未启动"
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
            }

            if (snap.casting) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HeroMetric("实时码率", formatBitrate(bitrateKbps), Modifier.weight(1f))
                    HeroMetric("已发帧数", "${snap.frames} 帧", Modifier.weight(1f))
                    HeroMetric(
                        "累计流量",
                        String.format(Locale.US, "%.1f MB", snap.bytes / 1024.0 / 1024.0),
                        Modifier.weight(1f),
                    )
                }
            }

            when {
                snap.casting -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onPreview,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = Color(0xFF0F766E),
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) { Text("全屏虚拟屏", fontWeight = FontWeight.SemiBold) }
                        FilledTonalButton(
                            onClick = onStopCast,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(alpha = 0.2f),
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) { Text("仅停投屏", fontWeight = FontWeight.SemiBold) }
                    }
                    TextButton(
                        onClick = onStopService,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "断开车机连接",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                }
                snap.serviceRunning -> {
                    Button(
                        onClick = onStartCast,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color(0xFF1D4ED8),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(" 开始导航投屏", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(
                            onClick = onPreview,
                            enabled = false,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(alpha = 0.16f),
                                contentColor = Color.White,
                                disabledContainerColor = Color.White.copy(alpha = 0.10f),
                                disabledContentColor = Color.White.copy(alpha = 0.45f),
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) { Text("查看虚拟屏", fontSize = 13.sp) }
                        FilledTonalButton(
                            onClick = onStopService,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White.copy(alpha = 0.16f),
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) { Text("断开车机", fontSize = 13.sp) }
                    }
                }
                else -> {
                    Button(
                        onClick = onStartServiceAndCast,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color(0xFF1E3A8A),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(" 一键导航投屏", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                    TextButton(
                        onClick = onStartService,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "仅连接车机（暂不投屏）",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            if (snap.lastError.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = 0.2f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        snap.lastError,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = Color.White.copy(alpha = 0.9f),
                    )
                }
            }
        }
    }

    // 2. 快捷出发（高频操作：置顶到主控台正下方）
    val matchedRule = if (scheduleEnabled) {
        NavFavorites.matchedRuleAt(timeRules, favorites, nowMinute)
    } else {
        null
    }
    val activeFav = (matchedRule?.let { hit -> favorites.firstOrNull { it.id == hit.favoriteId } })
        ?: favorites.firstOrNull { it.id == activeFavId }
        ?: favorites.firstOrNull()
    val mapLabel = NavFavorites.shortLabelFor(mapProvider)
    SectionCard(
        title = "快捷出发",
        subtitle = if (navAuto && activeFav != null) {
            if (matchedRule != null) {
                "按时段 · 用${mapLabel}前往「${activeFav.name}」"
            } else {
                "投屏后用${mapLabel}前往「${activeFav.name}」"
            }
        } else {
            "开启右侧开关后，投屏时自动拉起${mapLabel}导航"
        },
        iconPainter = painterResource(R.drawable.ic_ctrl_navigation),
        helpText = "可按时间段自动切换目的地，也可手动固定某个常用目的地；开启自动导航后，每次开始投屏会自动打开对应路线页前往生效的目的地。",
        action = {
            Switch(
                checked = navAuto,
                onCheckedChange = { on ->
                    navAuto = on
                    NavFavorites.setAutoStart(ctx, on)
                },
            )
        },
    ) {
        // 目的地选择置顶，方便出发前快速切换
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (navAuto) "目的地" else "目的地（开启上方开关后自动出发）",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (scheduleEnabled && matchedRule != null && activeFav != null) {
                Text(
                    "当前命中：${activeFav.name}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (favorites.isNotEmpty()) {
            val scheduleOption = "按时段"
            val destOptions = listOf(scheduleOption) + favorites.map { it.name }
            val selectedDest = if (scheduleEnabled) scheduleOption else activeFav?.name
            ChipRow(
                options = destOptions,
                selected = selectedDest,
                modifier = Modifier.alpha(if (navAuto) 1f else 0.68f),
            ) { picked ->
                if (picked == scheduleOption) {
                    NavFavorites.setScheduleEnabled(ctx, true)
                    scheduleEnabled = true
                    timeRules = NavFavorites.listRules(ctx)
                    nowMinute = NavFavorites.currentMinuteOfDay()
                } else {
                    val target = favorites.firstOrNull { it.name == picked } ?: return@ChipRow
                    NavFavorites.setScheduleEnabled(ctx, false)
                    scheduleEnabled = false
                    activeFavId = target.id
                    NavFavorites.setActive(ctx, target.id)
                }
            }
        } else {
            EmptyHint("添加家或公司地址，投屏时自动开始导航。")
        }
        ActionRow(
            title = "管理目的地与导航设置",
            subtitle = buildString {
                append(NavFavorites.labelFor(mapProvider))
                append(" · 已存 ${favorites.size} 个")
                if (timeRules.isNotEmpty()) append(" · ${timeRules.size} 条时段规则")
            },
            badge = if (scheduleEnabled) "按时段" else if (accessibilityOn) "全自动" else null,
            badgeTone = PillTone.Ok,
        ) { onOpenNav() }
    }

    // 3. 画面与投屏模式（收拢画质与 CarLife/UCar 模式选择）
    val currentMode = cfg.castMode
    SectionCard(
        title = "画面与投屏模式",
        iconPainter = painterResource(R.drawable.ic_ctrl_display),
        helpText = "车机仪表画布固定为 1024×600。若部分内容被车机底部状态栏遮挡，可适当调小画面高度（上下会自动补黑边）。\n\n" +
            "投屏模式说明：\n" +
            "• 虚拟屏：在独立虚拟屏启动标准版地图。\n" +
            "• 精简车机：调用高德（UcarSplashActivity）或百度（HiCarWelcomeScreen）内置精简车机界面，免 Root 无广告。\n" +
            "• CarLife：基于 CarLife 2.0（RSA/AES 加密与音视频通道）转发本机车联；支持免 Root 拉起 OPPO Car+ / 小米 CarWith / vivo Jovi / 百度 CarLife+（已 Root 的 OPPO 设备支持后台静默拉起）。",
        action = {
            TextButton(onClick = { showQuality = true }) {
                Text("调整", fontSize = 13.sp)
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                "画面高度",
                "${cfg.contentHeight}",
                "px",
                Modifier.weight(1f),
                showChevron = false,
            ) { showQuality = true }
            StatTile(
                "清晰度",
                bitrateValueLabel(cfg.bitrate),
                bitrateUnitLabel(cfg.bitrate),
                Modifier.weight(1f),
                showChevron = false,
            ) { showQuality = true }
            StatTile(
                "帧率",
                "${cfg.fps}",
                "fps",
                Modifier.weight(1f),
                showChevron = false,
            ) { showQuality = true }
        }
        Text(
            "投屏模式",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            CastMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = currentMode == mode,
                    onClick = { onCastMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = CastMode.entries.size,
                    ),
                    icon = {},
                ) {
                    Text(mode.label, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
        Text(
            currentMode.hint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // 4. 车机连接（直达配对弹窗）
    SectionCard(
        title = "车机连接",
        icon = Icons.Filled.Build,
    ) {
        ActionRow(
            title = "车机 Wi-Fi / 蓝牙配对",
            subtitle = if (cfg.carSsid.isNotBlank()) "当前车机：${cfg.carSsid}" else "扫码或输入车机热点",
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
    }

    if (showQuality) {
        var draftHeight by remember(showQuality) { mutableIntStateOf(cfg.contentHeight) }
        var draftBitrate by remember(showQuality) { mutableIntStateOf(cfg.bitrate) }
        var draftFps by remember(showQuality) { mutableIntStateOf(cfg.fps) }
        var customText by remember(showQuality) { mutableStateOf(cfg.contentHeight.toString()) }
        var customError by remember(showQuality) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showQuality = false },
            title = { Text("画质设置") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "画面高度（px）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChipFlow(
                        HEIGHT_PRESETS.map { if (it == 600) "600 全屏" else it.toString() },
                        heightLabel(draftHeight),
                    ) { picked ->
                        val h = picked.substringBefore(" ").toInt()
                        draftHeight = h
                        customText = h.toString()
                        customError = null
                    }
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { v ->
                            val clean = v.filter { it.isDigit() }.take(3)
                            customText = clean
                            val parsed = clean.toIntOrNull()
                            if (parsed != null && parsed in 160..600) {
                                draftHeight = parsed
                                customError = null
                            } else {
                                customError = null
                            }
                        },
                        label = { Text("自定义高度 160–600") },
                        singleLine = true,
                        isError = customError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (customError != null) {
                        Text(
                            customError.orEmpty(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Text(
                        "码率",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChipFlow(
                        BITRATE_OPTIONS.map { it.first },
                        bitrateLabel(draftBitrate),
                    ) { picked ->
                        draftBitrate = BITRATE_OPTIONS.first { it.first == picked }.second
                    }

                    Text(
                        "帧率",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ChipFlow(
                        listOf("24", "30"),
                        draftFps.toString(),
                    ) { picked -> draftFps = picked.toInt() }

                    Text(
                        "选 600 为全屏；数值越小，上下黑边越多。点「应用」一次性生效。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showQuality = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val h = customText.toIntOrNull()
                        if (h == null || h !in 160..600) {
                            customError = "请输入 160–600 的整数"
                        } else {
                            onApplyQuality(h, draftBitrate, draftFps)
                            showQuality = false
                        }
                    },
                ) { Text("应用") }
            },
        )
    }
}

@Composable
private fun HeroMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.16f),
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, fontSize = 11.sp, color = Color.White.copy(alpha = 0.78f))
            Text(value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
    }
}

private fun heightLabel(height: Int): String? = when {
    height == 600 -> "600 全屏"
    height in HEIGHT_PRESETS -> height.toString()
    else -> null
}

private fun bitrateLabel(value: Int): String =
    BITRATE_OPTIONS.firstOrNull { it.second == value }?.first ?: "${value / 1000}k"

private fun bitrateValueLabel(value: Int): String =
    BITRATE_OPTIONS.firstOrNull { it.second == value }?.first?.removeSuffix("M")
        ?: "${value / 1000}"

private fun bitrateUnitLabel(value: Int): String =
    if (BITRATE_OPTIONS.any { it.second == value }) "Mbps" else "kbps"

private fun formatBitrate(kbps: Long): String =
    if (kbps >= 1000) {
        String.format(Locale.US, "%.1f Mbps", kbps / 1000.0)
    } else {
        "$kbps kbps"
    }
