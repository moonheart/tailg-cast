# 更新日志 (Changelog)

本文件记录 **王者骑行助手 (`tailg-cast`)** 各版本的变更内容。每次通过 `v*` 标签触发 GitHub Actions 发版时，CI 会自动从本文件中提取对应版本的更新说明作为 Release Notes。

## [v0.7.1] - 2026-12-30

### 新增
- **关于页添加 GitHub 入口**：在「设置 → 关于与免责声明」弹窗中新增 `GitHub`（`moonheart/tailg-cast`）信息行及「开源仓库」「问题反馈」两个按钮，点击可直接跳转浏览器打开仓库或 Issues 页面。

## [v0.7.0] - 2026-12-29

### 新增
- **导航中每分钟自动检查是否到达终点**：`NavAccessibilityService` 在投屏地图运行时每 `60s` 采样虚拟屏可见文本，由 `NavArrivalDetector` 识别高德/百度到达总结页（如「终点附近停车场」「找到目的地了吗」「用时XX分钟 + 最高XXkm/h」等），避开路线规划页与导航中界面；检测到到达后自动执行停止投屏、强退地图（`am force-stop`）、停止 `ProbeService` 后台服务（保留无障碍服务开启），并发送「已到达终点」提醒通知（同一次投屏去重）。
- **桌面图标长按快捷方式**：新增 `start_nav`（「开始导航」）与 `stop_nav`（「停止导航」）静态快捷方式及无界面透明中转 `ShortcutActionActivity`，支持长按图标（或拖到桌面）一键启动投屏导航，或一键停止投屏、退出地图并停后台服务。
- **通知栏点击进入 App**：为 `ProbeService` 的常驻前台通知与 `NavAccessibilityService` 的到达提醒通知补齐跳转 `MainActivity` 的 `PendingIntent`（`NEW_TASK | SINGLE_TOP | CLEAR_TOP`）。

## [v0.6.2] - 2026-12-22

### 修复
- **修复 ColorOS 17 / Android 17 手机息屏后投屏全黑**：Android 17 的 `DisplayGroupAllocator` 会将常规虚拟屏强制归入主屏 `DisplayGroup 0`，导致主屏息屏时虚拟屏随之一并进入 `DOZE_SUSPEND` 黑屏。现改为在 Android 17+ 以 `shell (uid=2000)` 身份通过 `VirtualDeviceManager`（绑定 `COMPANION_DEVICE_APP_STREAMING` 并去掉 `FLAG_OWN_DISPLAY_GROUP`）创建虚拟屏，获得独立 `DisplayGroup` 与 `PowerGroup`，手机息屏后持续推送清晰地图画面。
- **修复 `PrivKitBridge` 已连接时 `RootShell` 被未连接的 `ShizukuBridge` 覆盖**：`CastApp` 订阅 `PrivKitBridge.connected`，特权服务在线时优先绑定 `PrivKitBridge`，避免 `id -u` / 布局检测 / 自动导航拉起报错 `Shizuku 未连接/未授权`。
- **修复独立 `app_process` 助手跳过输入/保活初始化**：修复 `VdHelperMain.main()` 在调用 `init()` 前提前赋值 `sCtx` 导致 `prepareInput()` 与 `preparePower()` 被跳过的问题，恢复自动点击「开始导航」与内嵌预览小窗触控。

## [v0.6.1] - 2026-12-17

### 修复
- **修复 ColorOS 17 / Android 17（API 37）下仪表无法进入投屏模式**：显式声明并运行时申请 Android 17 新增的 `ACCESS_LOCAL_NETWORK`（本地网络）权限，解决手机连上车机热点后 `192.168.10.x` 局域网通信被系统拦截、车机无法接入 `17818`/`15456`/`18888` 端口的问题。

## [v0.6.0] - 2026-12-15

### 新增
- **按时间段自动切换目的地**：支持配置多条时间段规则（含跨午夜时段，如 `13:00–05:00`），首次开启自动生成早晚默认通勤规则（公司 / 家）；投屏自动拉起导航时按当前时间自动命中目的地，未命中时回退手动默认目的地。
- **快捷出发卡片优化**：目的地选择置顶到卡片最前方，支持一键切换「按时段」或手动固定目的地；高德地图 / 百度地图切换统一收纳到二级「管理目的地与导航设置」页。
- **CarLife 2.0 转发链路增强**：完善 `CarlifeBridge`、`CarlifeHost`、`CarlifeDecoder`、`CarlifeAudio` 与 `AvcFraming` 的音视频转发与多品牌车联适配。

### 修复
- **修复 ColorOS 17 / Android 17（API 37）虚拟屏与内嵌预览小窗无法操作**：Android 17 移除了 `InputManager.getInstance()`；`VdHelperMain` 改为依次回退 `InputManagerGlobal.getInstance()` → `InputManager.getInstance()` → `Context.INPUT_SERVICE` → `IInputManager`，恢复触摸与按键注入及自动点击开始导航。
- **修复开始投屏时内嵌预览小窗首帧黑屏**：修复解码器启动早于编码器产出 `SPS/PPS` 导致的黑屏竞态，`PreviewDecoder` 与预览 Sink 会在收到首包配置帧时自动补齐并请求关键帧，无需再切换 Tab 刷新画面。

## [v0.5.0] - 2026-11-30

### 新增
- **启动自动开启无障碍**：App 启动时检测导航无障碍服务，未开启则在后台依次尝试「直接写入（已授予 `WRITE_SECURE_SETTINGS`）→ priv-kit → Shizuku → Root」，保留系统里已有的其它无障碍服务；成功后服务立即连接，失败只提示一次，并在弹窗里给出 `adb shell pm grant com.tailg.cast android.permission.WRITE_SECURE_SETTINGS` 的授权方法。
- **全量官方清理/诊断指令**：主题页诊断清理补齐官方 `OTA act=1/5/6`、`RIDE clean`、`COREDUMP REQUEST(result=0)`、`UPDATE` / `8773EWP_UPDATE GET_DISKSPACE`、`INSIDENAVI remove_cache` 等指令。

### 修复
- **Wi-Fi / 17818 主题上传完全对齐官方**：
  - 修复点击换主题时停止 `ProbeService` 顺带调用 `WifiLink.release()` 导致车机 Wi-Fi 立刻断开的问题（新增 `keepWifiOnStop` 保持热点不断开，断线自动重连）。
  - 修复大主题包（28~30MB）传输超过 6 秒时 `17818` 控制口被车机超时踢断的问题：补齐首包握手（`TUC GET` + `01 01` + `01 17`）、2 秒周期 `02 01` 心跳保活、收到车机 `02 01` 立刻回包、`auto_power_off_state=1` 时补发 `OTA act=7`，以及安装后 22 秒合成窗口 + 5 秒轮询。
  - `ProbeService` 收到车机 `02 01` 心跳帧同样立刻回复 `02 01`。
- **BLE 通道完全对齐官方协议**：
  - 修复 BLE 上行发包封帧协议：按官方 `ir` / `vf` / `l2` 实现 `\0` + 2 字节校验和 + 100 字节分片 + 固定 104 字节 `[0xFE, seqHi, seqLo, payload, 0xFF, 0x00...]` 封帧，解决车机忽略裸 JSON 上行指令的问题。
  - 连接状态机改为严格串行：`requestConnectionPriority(HIGH)` → `discoverServices`（5s 重试）→ `WRITE_TYPE_NO_RESPONSE(1)` + CCCD `2902` → `requestMtu(247)`（失败降级 + 3.5s 超时）→ 就绪后后台发送 `msg_id=13` / `TUC GET` / `PAIR get_pairinfo` / `CAR_INFO`。
  - 新增 `onCharacteristicWrite` 回调驱动串行写队列（3s 超时兜底）、256 包重传缓存（响应车机 `packet_loss_index` / `cur_package_index`）以及 10 秒无数据看门狗。
- **主题安装被误报为 Broken pipe**：`act=4 type=1 result=0` 表示车机已受理安装，之后车机重启断开 17818 是正常现象。现在会显示「安装已提交，仪表重启后请查看主题」，不再报“上传失败”。
- **正确识别车机任务状态**：`upresult=0` 视为上一个主题安装成功（不再叫“未完成任务”）；`upresult=3` 视为“已收齐未安装”，新上传前先用 `act=5` + `act=6` 清掉暂存区释放空间。
- **档位检查对齐官方**：有效驻车/空挡值为 `-1 / 0 / 255`，不再用 `gears > 0` 误拒 255，同时仍拒绝 `gears=3` 这类非驻车档。
- **空间提示更明确**：车机可用空间低于包体两倍时提示“可能报 upresult=1，建议清理或改用精简主题”。
- **主题安装结果上报云端**：安装成功/失败后自动调用官方 `api/theme/notifyUpgradeStatus`（`status_code=502/501`），参数用云端 token、车机 UC 版本、主题 `themeversion` 和本地 task。云端不认 task 或网络失败只写 `THEME_CLOUD` 日志，不影响车机安装。
- **启动时误报「特权服务未检测到」**：`PrivKitBridge` 新增 `connected` / `startupDone` 两个 `StateFlow`，首页授权提醒、权限中心与「我的」页改为订阅连接状态；启动时自动连接流程没结束前不再弹「有授权尚未就绪」，连接成功后警告自动消失，不再需要点进权限页才刷新。
- **无障碍状态同样改为可观察**：`NavAccessibility.enabled` 用 `StateFlow` 广播，启动自动开启成功后首页「管理常用目的地」会立即从「手动点击开始导航」变为「全自动」，不会停留在旧状态。
- **仪表主题上传文件名对齐官方**：按官方云端 `theme_file_name` / `ini_file_name` 规则重命名上传文件，改为 `<ThemeID>_<版本>_theme_<md5前10>_config.ini` 与 `..._package.zip`。
- **补齐官方安装前复查与任务防串台**：文件传完后先发一次 `THEME act=4 type=0` 复查车辆状态，再发 `act=4 type=1` 触发校验安装；`act=1` 回包不再按 `func` 过滤，避免车机卡在 `WALLPAPER` 任务时误报未应答。

## [v0.4.0] - 2026-11-20

### 新增
- **CarLife 车联转发模式**：新增 `CarlifeBridge`（`127.0.0.1:7240/8240/9340`）将本机 CarLife H.264 视频流零重编码转发给台铃仪表；已 Root 设备（KernelSU/Magisk）支持通过 `su` 自动拉起系统 Car+ 连接，未 Root 设备需先在系统 Car+ 手动点「去连接」。
- **高德 / 百度导航精简车机版 (UCar)**：虚拟屏模式新增「导航精简车机版 (UCar)」开关，分别通过高德 `UcarSplashActivity` 与百度 `HiCarWelcomeScreen` 免 Root 拉起无广告、大地图的精简车机界面。
- **主题空间诊断与急救工具**：主题页新增 `diskspace` / `themespace` 查询与 `act=5/6` 残留清理、`THEME` / `WALLPAPER` 暂存区覆盖清理（不触发安装）、导航缓存清理，以及 ~1KB 占位壁纸包一键生成；`ThemeServer` 日志同步落盘至 `sessions/` 并补齐 `TUC` 握手等待与 `act=1` 重试。
- **收藏点改用地图优先添加**：点「添加收藏点」直接打开地图，不再需要手填经纬度；地图顶部可搜索地名/门牌地址（百度网页搜索，失败回退 OpenStreetMap Nominatim，均无需 key），也可直接点地图选点。
- **选点页新增备注字段**：备注作为收藏点名称（留空则用搜索到的地点名，再留空用「收藏点 N」），搜索到的地址自动保存；新收藏点保存后自动设为当前目的地。坐标统一转为 GCJ-02。

### 修复
- **修复 CarLife 首帧黑屏**：`CastEngine.pushExternalH264` 支持从首帧 `SPS+PPS+IDR` 合并包中提取并缓存 `codecConfig`，避免预览解码器重建后无参数黑屏。

## [v0.3.0] - 2026-11-14

### 新增
- **仪表互联（音乐 / 通知 / 来电 / 短信）**：
  - 监听系统媒体会话实时同步歌名、歌手、专辑与播放状态至仪表盘（`MUSIC`），并支持车机端暂停/播放/上一首/下一首双向控歌；
  - 监听通知栏推送微信/QQ/钉钉/飞书或全部应用通知（`msg_id=2`，Wi-Fi 下附带应用图标）、短信提醒（`msg_id=6`）以及来电弹窗与挂断自动关闭（`msg_id=3` / `9`）。
- **蓝牙钥匙控车（`BT_KEY`）**：支持解锁、锁车设防（`control_lock`）与 1~5 档无感解锁感应距离设置（`distance_set`）。
- **胎压监测与报警设置（`TIRE`）**：实时解析前/后轮胎压、胎温、异常状态及传感器配对信息，支持 `bar` / `psi` 单位切换及高低压/高温报警阈值下发。
- **车机扩展工具**：新增语音文本播报（`AUDIO / send_text`）、仪表环境信息同步（天气/指南针/GPS 信号）、离线地图城市管理（`INSIDENAVI`）及诊断日志抓取（`COREDUMP`）。
- **自制壁纸一键打包**：支持从本地图片或 MP4 视频直接生成符合官方规范的自制壁纸包（`*_config.ini` + `*_package.zip`）并上传。
- **Wi-Fi & 蓝牙全量原始抓包模式**：可在「设置 → 运行日志」中开关，将 `17818`/`19000` 与 `BLE` 收发的未裁剪原始字节写入 `raw_packets.log`。

### 修复与优化
- **重写主题与壁纸上传状态机**：区分 `THEME`（仪表主题）与 `WALLPAPER`（仪表壁纸），完整实现 `17818` 与 `19000` 双通道 `$FILE` 分片握手机制、断点丢包重传与 `act=1/2/3/4/5/6` 校验。
- **自制壁纸包兼容**：[ThemePackage](tailg-cast/protocol/src/main/kotlin/com/tailg/protocol/ThemePackage.kt) 保留原始 `*_config.ini` 文件名并兼容 `WallpaperName` / `PackMd5` 字段。

## [v0.2.1] - 2026-11-14

### 新增与优化
- **首页权限缺失提醒**：投屏页顶部新增按需提醒横幅，仅当特权运行环境未就绪或基础运行权限缺失时展示，点击直接跳转至「授权与权限中心」。
- **电瓶车自适应应用图标**：全新绘制电瓶车轮廓 + 黄色闪电自适应图标（`AdaptiveIcon`），替换原纯色闪电占位图标。

## [v0.2.0] - 2026-11-14

### 新增
- **接入 `priv-kit` 特权运行环境（`0.21.0`）**：引入官方 `PrivilegeScaffold` 授权界面，统一支持 Root、无线调试通知栏直接配对（附使用教程）、手动 ADB 以及外部 Shizuku，并将 `VdUserService`（`IVdHelper`）接入 `CastEngine` 创建并控制虚拟屏。
- **投屏卡片内嵌实时虚拟屏预览**：投屏期间在首页卡片内直接渲染高德/百度导航虚拟屏画面（`EmbeddedMirrorPreview`），支持单指拖动与双指缩放触控回传，并保留「全屏虚拟屏」大屏入口。
- **统一「授权与权限中心」**：将特权运行环境、基础运行权限（蓝牙 / Wi-Fi / 通知）、后台省电白名单与无障碍导航服务收口至「我的 → 授权与权限中心」单一入口。

### 优化与精简
- **精简「我的车机」卡片**：将车机扫码配对、热点与密码编辑收纳至「车机 Wi-Fi / 蓝牙配对」弹窗，主卡片仅保留 3 个核心入口。
- **清理过时交互**：移除已废弃的「协议自检」入口以及投屏页冗余的「虚拟屏与调试」二次弹窗。
- **动态版本展示**：「关于与免责声明」自动读取安装包 `versionName`。

## [v0.1.0]

### 新增
- 首个公开版本：支持台铃车机 Wi-Fi / 蓝牙连接、虚拟屏导航投屏、仪表主题与壁纸上传、常用目的地快捷出发与云端车况查询。
