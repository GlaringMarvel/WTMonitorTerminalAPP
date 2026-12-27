# 战雷战术终端 · Android 项目地图

单模块 Kotlin / Jetpack Compose。源码相对 `app/src/main/java/com/fishfy/wtmonitorterminal/`，测试相对 `app/src/test/java/com/fishfy/wtmonitorterminal/`。下表按功能列文件、入口和测试类，优先搜符号。

## 页面与生命周期

| 要改什么 | 文件与入口 | 关键测试 |
|---|---|---|
| 三个主页、详情返回栈、方向与常亮 | `MainActivity.kt`：`onCreate`、`Tab`、`Detail`；`ui/Design.kt`：`TerminalTheme` | `P6NavigationUiTest` |
| 有图时全屏与收起功能栏、系统栏、逐级返回 | `MainActivity.kt`：`mapWindow`、`onWindowFocusChanged`；`settings/LocalSettings.kt`：`MapWindowOptions`、`reset`。窗口选择仅存本机，导入保持，重置地图或全部时清除 | `MapWindowUiTest`、`P6DefaultsTest`、`P6ConfigUiTest` |
| 前后台、局域网权限、切网重连 | `MainActivity.kt`：`onResume`、`onPause`、`onStop`；`TerminalModel.kt`：`refreshPermission`、`ConnectionRequests.configure`、`networkChanged` | `P6LifecycleTest`、`P5TouchUiTest` |
| 设置首页、双路连接 | `ui/Pages.kt`：`SettingsPage`；`ui/Connections.kt`：`GamePage`、`LinkPage` | `TerminalUiTest` |
| 地图布局、快捷区、探测圈与缩放 | `ui/MapPage.kt`：`WaitingMapLayout`、`BattleMapLayout`；`ui/QuickControls.kt`：`QuickControls`；`ui/BattleCanvas.kt`：`BattleCanvas` | `MapPageLayoutTest`、`P5CanvasUiTest` |
| 全屏和功能栏按钮、收起时单击及空闲隐藏 | `ui/MapWindowActions.kt`：`MapOverlay`、`MapWindowActions`；`ui/BattleCanvas.kt`：统一手势判断 | `MapOverlayTest`、`MapWindowUiTest`、`P6ViewportUiTest` |
| 玩家阵营、搜索、标记与组队 | `ui/PlayersPage.kt`：`PlayersContent`；`domain/Players.kt`：`filterPlayers`、`identify`、`PlayerDirectory.accept` | `P5PlayersUiTest`、`PlayerDirectoryTest` |

## 数据与绘制

`TerminalModel.kt` 的 `init` 独立收集 8111 和数据链，交给 `data/maps/MapRuntime.kt` 的 `updateGame`、`updateLink`。排查丢图层先看 `refresh` → `render` → `publishMarkers`；换局看 `clearBattle`。集成回归：`MapRuntimeTest`。

| 要改什么 | 目录 | 文件与入口 | 关键测试 |
|---|---|---|---|
| 8111 轮询、战局边界、票数 | `data/game` | `GameClient.kt`：`GameClient.run`；`Battle.kt`：`state`、`map`、`hud`；`TicketEstimate.kt`：`eta` | `GameMapPollingTest`、`TicketEstimateTest` |
| 数据链会话、解码、过期 | `data/link` | `Session.kt`：`Session.run`；`Protocol.kt`：`Decoder.feed`；`LinkState.kt`：`Feed.stale` | `data/link/SessionTest`、`data/link/ProtocolTest` |
| 底图识别、手选、公开布局 | `data/maps` | `MapIdentity.kt`：`match`；`MapRuntime.kt`：`selectManual`；`PublicLayout.kt`：`replace` | `MapIdentityTest`、`PublicLayoutTest` |
| 跨图投影、手势、自动视角 | `domain` | `MapProjection.kt`：`WorldBounds.reproject`；`MapViewport.kt`：`gesture`；`AutoView.kt`：`camera` | `MapProjectionTest`、`AutoViewTest` |
| 数据链本人跟随、暂停和回位 | `domain` → `data/maps` | `LinkPlayerFollow.kt`：`followTarget`、`view`；`MapRuntime.kt`：`applyFollow`、`transform`、`finishGesture`、`onFollowFrame` | `LinkPlayerFollowTest`、`MapRuntimeTest`、`P5CanvasUiTest` |
| 点位、争夺动画、轨迹与残影 | `domain` | `MapMarkers.kt`：`gameMarkers`；`GameTracks.kt`：`update`；`LinkTracks.kt`：`observe` | `MapMarkersTest`、`LinkTracksTest` |
| 上标、弹药筛选、图标绘制 | `domain` → `ui` | `TargetInfo.kt`：`playerInfo`、`ammoInfo`、`TargetInfo.select`；`MapSymbols.kt`：`MapSymbols.draw` | `P5TargetInfoTest`、`MissileSymbolTest` |

**数据链 v2/v3 协议要点（线格式真值：`D:\Bronya\Desktop\AGY-WIRE-SPEC.md`）**

- `Protocol.kt`：`VERSION_V3` 为优先版本；`Packet.flags` 保存外层帧头标志。`Decoder(fallback, version)` 校验 SNAP 内部头版本并接受 `version=0`（任选，仅测试便利）。v2 实体的行长为陆地 33 B / 空战 45 B / 弹药 34 B；v3 在每条记录末尾追加 `observer_count u8 + confidence_flags u8` → 35/47/36 B，解析到 `Entity.observerCount/confidenceFlags` 与 `Munition.observerCount/confidenceFlags`（v2 为 null），`Snapshot.version` 记录 SNAP 头版本。`feed(packet)` 按 `packet.flags & FRAME_FLAG_LZ4` 逐帧解压 `u32 LE raw_len + 裸 LZ4 block`（`decompressLz4Block`，先校验 `raw_len ∈ 1..262144`）；META 与非 SNAP 帧不得带压缩标志。`Packet.fields()` 只按字面空格切分、跳过连续空格、同名键首次出现生效。`encodeNick` 按 RFC 3986 百分号编码（空格 `%20`，字面 `+` 保留）。
- `Session.kt` / `Transport.kt`：心跳优先 `Hello v=3 [lz4=1] [nick=…]`；`Welcome` 回显决定 `version`、`lz4`（回 v=2 也接受）。旧 Hub 用 `BYE code=1` 拒绝 v3 时自动降级 v2 立即重连（`loseHeartbeat`），只有 v2 也被拒才永久停止。`DataHello` 的 `v`/`lz4` 必须与 HB 协商一致，v3 的 `DataAck` 必须回 `v=3`；正式流与降级流各用协商版本的独立 `Decoder`。`LinkStatus.protocol/lz4` 显示协商结果（`Connections.kt` 的链路提示）。
- 本人昵称由 `TerminalModel` 提供给 `Session`。握手时为空则 `Hello` 省略 `nick`，保留 Hub 账号默认值。收到 `Welcome` 后用握手发起时的 `offeredNick` 初始化已上报值。`tick` 在心跳通道比较编码后的昵称，非空变空时发一次正文为 `nick=` 的 `Stats`，写成功后才更新记录。正式流和仅玩家流共用此逻辑。Hub 无单独回执，清空不保证切换房间。
- 旧版 v2 字节布局保持兼容，不能单边改动；改动协议时同步 `ProtocolTest`、`SessionTest` 与本文件。

## 配置与地图资源

| 要改什么 | 文件与入口 | 关键测试 |
|---|---|---|
| 选图与显示选项 | `ui/Pages.kt`：`MapSettingsPage`；`ui/MapOptions.kt`：`MapDisplayPage`、`MapEffectsSection` | `MapOptionsUiTest` |
| 玩家与弹药字段、图标尺寸 | `ui/InfoOptionsPage.kt`：`PlayerInfoPage`、`AmmoInfoPage`；`settings/InfoOptions.kt`：`InfoOptions`、`AmmoOptions` | `P5OptionsUiTest`、`AmmoIconOptionsTest` |
| 默认值、读写与导入导出 | `ui/ConfigPage.kt`：`ConfigPage`；`settings/` 下 `Connection.kt`：`Preferences`；`LocalSettings.kt`：`change`；`Config.kt`：`prepareConfig`、`exportConfig`、`reset` | `P6SettingsTest`、`P6ConfigUiTest` |
| 图库与离线 ZIP | `ui/Pages.kt`：`LibraryPage`；`data/maps/MapLibrary.kt`：`select`、`confirmImport`；`data/maps/MapZip.kt`：`readMapZip` | `MapImportUiTest`、`MapZipTest` |
| 手动增量更新 | `ui/MapUpdatePage.kt`：`MapUpdatePage`；`data/maps/` 下 `MapLibrary.kt`：`checkUpdate`、`confirmUpdate`；`MapManifest.kt`：`readMapManifest`；`MapUpdate.kt`：`MapDownloads.stage`；`MapStore.kt`：`Pending.commit` | `P6MapUpdateTest`、`P6LibraryTest` |

## 改动边界与交付

- 玩家目录与同帧 `Snapshot.players` 逐项对应，只排序筛选结果。换图不等于换局，不把旧帧投到新图。
- 正式和仅玩家 SNAP 的 `receivedAt` 始于读包，沿 `Session` → `Feed.changedAt` → `LinkStatus` → `PlayerDirectory` 传递。重复序号和排队不续期。跟随仅接受同帧有效的 `identity.me`，3 秒即过期。重识别期间保留视角，按战局、场景和实际边界判断是否换图。
- `PlayerInfoPage`、`MapDisplayPage` 共用 `Preferences.linkFollow`。完整配置可选整组 `link_follow`，旧配置默认关闭。开启后独占视角，失效停留，关闭恢复原 8111 选择。跟随倍率 0.25–50×，一般手势 1–16×，原 8111 跟随 1–10×。仅真捏合在手势结束时合并保存。完全模式使用 `LinkTracks.selfPath` 和 `FollowSample` 同步图标和相机，手动查看时图标仍移动。
- 8111 和数据链独立重连。地图更新须先确认、校验通过后原子启用，失败保留旧库。
- 本机回归：`./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。实包用例需设置 `WT_MAP_ZIP`。
- 真机回归入口为 `app/src/androidTest` 的 `MapDeviceTest`，运行 `:app:connectedDebugAndroidTest`。使用已解锁、无连接资料的独立 Debug 包和全屏手势导航，允许调试版启动。用例加载临时网格和虚构玩家，测试结束恢复本机偏好。不会替换正式版。
- 当前正式版 `1.0.3` 使用 `versionCode = 9`，可覆盖 1.0.0 至 1.0.2。外部签名用 `tools/Sign-Release.ps1`，私钥留在仓库外。不提交 `dist/`、真实连接资料或口令。示例在 `release-assets/examples/`，用 `ReleaseExampleTest` 验证。安装配置见 `首次使用.md`。
- 每次更新都在根目录 `更新日志.md` 顶部补充面向用户的说明，保留历史条目。写清新增或修复了什么、谁会受影响、从哪里操作、怎么确认生效。发版时标明版本、升级方式、附件选择和已知限制，同步 `README.md`、`首次使用.md` 及示例说明的版本和入口。
