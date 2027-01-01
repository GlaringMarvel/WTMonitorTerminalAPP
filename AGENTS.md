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

**数据链 V4 布局 2 和告警**

- 以 `D:\Agent code\Agent Chat\数据链V4布局2-APP对接文档.md` §2、§3、§7、§9 为准。Hub 与 FRP 只消费观看口 META(21) 和 SNAP(19)。合房与去重由 Hub 完成，FRP 转发单源数据。观看行无 team，弹药无阵营。
- `Session.kt`、`Transport.kt` 的 Hello 和 DataHello 始终发送 `v=4 snap_layout=2`。`Packet.handshake` 在折叠字段前拒绝重复、空值或非规范的协商键。Welcome 和 DataAck 必须唯一回显版本与布局，DataAck 要求 `ok=1`，`code` 只能省略或为 0。初始拒版或旧布局停止本次请求，绝不降版。坏探针可换同源节点。DataHello 用当前令牌，只有 HB 获准后才请求 LZ4，各探针单独记录许可。
- `Protocol.kt` 按小端解析。仅获准的 SNAP 可按帧置 0x80，先验 raw_len 在 1..262144 再解裸 LZ4。布局号只在握手中出现。内部头 33 B，陆空核心 32/44 B，观测尾 2 B，行长 34/46 B。state 后紧接 protect 和有效位。按位检查 0x17，仅正式地面玩家允许 0x37，0x20 在观测尾后加 12 B 方向。0x08 已废止。Bomb 固定 36 B，Rocket 另有 1 B 跟踪位，按目标与 Q 位分别追加 4/12 B。u32 转 Long，模式修订用 ULong。结构错误拒绝整帧，方向、目标关系和 Q 独立判定。
- 正式和仅玩家流使用独立 Decoder。META 按段、槽、修订暂存，坏 META 或 SNAP 丢弃本批。正式关键帧只提交本批匹配的名称。DataStart 后首帧必须是关键帧，收到有效正式页才关闭仅玩家流，确认前忽略旧降级页。保留 5 秒心跳超时和 10 秒正式流宽限，身份、会话和许可一致时保留活跃 Data 的名称表，恢复后等新帧。撤销许可时重新探测。
- 每次解出的正式关键帧即使同号也通过 `Peer.next` 和 `Feed.accept`。同通道普通同号帧不续期。通道、模式、布局、序号回退和关键帧边界合并只增一次 stream。跨 Session 由 `TerminalModel` 续接，回主线程校验请求代次与本人昵称。普通文本按 ASCII 空格切分，同名首次生效。昵称用 UTF-8 路径百分号编码，保留加号。Hello 空昵称省略，清空发一次 `Stats nick=`，写成功再更新记录。改名后等新基线，切源或换房不沿用旧标记、菜单、轨迹或告警。
- `domain/ThreatAssessment.kt` 只用同帧唯一、存活、位置有效且编号无歧义的友方本人。按本人载具类型选择告警参数，空中布局只影响行宽与炮线。保留 APP 地面默认 100/150/200 m、1.4/4/5 km 和空中默认 500/750/1000 m、7/20/25 km，未知类型使用空中默认。后端地面 5/10/15 m、3/5/7 km 用自定义参数回归。无资格时锁定数为 null，计数独立于显示筛选。新帧缺项立即撤销，满 3 秒清数据链图层并禁止操作末帧，保留有效 8111 和底图。
- `InfoOptions.kt`、`Config.kt` 仅在旧玩家三组中过滤精确名称 `RELOAD`，过滤后的空组只显示图标。装填字段、动画和绿条已注释停用。玩家和载具上标居中固定在图标中心上方 6 dp，允许重叠。弹药上标继续避让。保护、位移、跟随和告警刷新独立保留。
- 协议改动同步本文件和测试。`app/src/test/resources/frontend-v4` 只供 JVM 和 androidTest，08、09 是拒收 V3/V2 的负例，17～21 依次是 M1+D1、M1+Z1、F1、D2、M2+W1。回归见 `ProtocolTest`、`FrontendV4FixtureTest`、`SessionTest`、`ThreatAssessmentTest`、`MapRuntimeTest`、`P5RenderingTest`、`MapRenderStressTest` 和 `MapDeviceTest`。

## 配置与地图资源

| 要改什么 | 文件与入口 | 关键测试 |
|---|---|---|
| 选图与显示选项 | `ui/Pages.kt`：`MapSettingsPage`；`ui/MapOptions.kt`：`MapDisplayPage`、`MapEffectsSection` | `MapOptionsUiTest` |
| 玩家与弹药字段、图标尺寸 | `ui/InfoOptionsPage.kt`：`PlayerInfoPage`、`AmmoInfoPage`；`settings/InfoOptions.kt`：`InfoOptions`、`AmmoOptions` | `P5OptionsUiTest`、`AmmoIconOptionsTest` |
| 默认值、读写与导入导出 | `ui/ConfigPage.kt`：`ConfigPage`；`settings/` 下 `Connection.kt`：`Preferences`；`LocalSettings.kt`：`change`；`Config.kt`：`prepareConfig`、`exportConfig`、`reset` | `P6SettingsTest`、`P6ConfigUiTest` |
| 图库与离线 ZIP | `ui/Pages.kt`：`LibraryPage`；`data/maps/MapLibrary.kt`：`select`、`confirmImport`；`data/maps/MapZip.kt`：`readMapZip` | `MapImportUiTest`、`MapZipTest` |
| 手动增量更新 | `ui/MapUpdatePage.kt`：`MapUpdatePage`；`data/maps/` 下 `MapLibrary.kt`：`checkUpdate`、`confirmUpdate`；`MapManifest.kt`：`readMapManifest`；`MapUpdate.kt`：`MapDownloads.stage`；`MapStore.kt`：`Pending.commit` | `P6MapUpdateTest`、`P6LibraryTest` |

- `Preferences.link` 保存 Hub，`frpLink` 保存 FRP。冷启动选择 Hub，遵守其自动连接开关。编辑标签与运行来源独立，切网重连仍使用本次选择。旧配置固定入 Hub。v3 配置的完整备份使用 `links.hub/frp`，单套导出仅含所选来源。见 `DualSourceTest`、`P6ConfigUiTest`。
- 告警参数见 `settings/WarningOptions.kt` 和 `ui/WarningOptions.kt`，在原玩家页和弹药页展开。主开关默认关闭，陆空独立保存。相关测试见 `P5OptionsUiTest`。

## 改动边界与交付

- 玩家目录与同帧 `Snapshot.players` 逐项对应，只排序筛选结果。换图不等于换局，不把旧帧投到新图。
- 正式和仅玩家 SNAP 的 `receivedAt` 始于读包，沿 `Session` → `Feed.changedAt` → `LinkStatus` → `PlayerDirectory` 传递。重复序号和排队不续期。跟随仅接受同帧有效的 `identity.me`，3 秒即过期。重识别期间保留视角，按战局、场景和实际边界判断是否换图。
- `PlayerInfoPage`、`MapDisplayPage` 共用 `Preferences.linkFollow`。完整配置可选整组 `link_follow`，旧配置默认关闭。开启后独占视角，失效停留，关闭恢复原 8111 选择。跟随倍率 0.25–50×，一般手势 1–16×，原 8111 跟随 1–10×。仅真捏合在手势结束时合并保存。完全模式使用 `LinkTracks.selfPath` 和 `FollowSample` 同步图标和相机，手动查看时图标仍移动。
- 8111 和数据链独立重连。地图更新须先确认、校验通过后原子启用，失败保留旧库。
- 本机回归：`./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest`。实包用例需设置 `WT_MAP_ZIP`。
- 真机回归入口为 `app/src/androidTest` 的 `MapDeviceTest`，运行 `:app:connectedDebugAndroidTest`。使用已解锁、Hub、FRP 和 8111 均无连接资料的独立 Debug 包和全屏手势导航，允许调试版启动。用例加载临时网格、虚构玩家和 v4 样例，测试结束恢复本机偏好。不会替换正式版。
- 当前正式版 `1.0.4` 使用 `versionCode = 10`，可覆盖 1.0.0 至 1.0.3。外部签名用 `tools/Sign-Release.ps1`，私钥留在仓库外。不提交 `dist/`、真实连接资料或口令。示例在 `release-assets/examples/`，用 `ReleaseExampleTest` 验证。安装配置见 `首次使用.md`。
- 每次更新都在根目录 `更新日志.md` 顶部补充面向用户的说明，保留历史条目。写清新增或修复了什么、谁会受影响、从哪里操作、怎么确认生效。发版时标明版本、升级方式、附件选择和已知限制，同步 `README.md`、`首次使用.md` 及示例说明的版本和入口。
