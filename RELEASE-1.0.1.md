# 战雷战术终端 Android v1.0.1

正式版 v1.0.1 适用于 Android 11 及以上。从 v1.0.0 正式版升级时，直接安装新 APK 并选择更新，不要先卸载。地图包与上一版相同，已导入的用户无需重导。

## 地图匹配修复

- 修复幽邃峡谷等低对比度地图漏匹配的问题。8111 原图与唯一一张已安装底图的字节完全一致时，只要通过格式、尺寸、不透明度和最低纹理检查，就不再受视觉比对的高纹理门槛限制。
- 对不同压缩或缩放的候选继续使用严格的纹理和图像相似度检查。
- 保留纯色占位图、透明图、动画图、异常尺寸和重复候选保护。
- 新增场景不需要写入应用名单。导入或更新图库后会用当前可信原图重新识别；未配置坐标的新图可以识别，但不会叠加数据链。低对比度地图请保留游戏原始文件，不要重新压缩。

## 本地验证

- Debug、Release 均构建成功。51 个测试套件共 397 项全部通过，0 跳过。两版 Lint 均为 0 错误，Debug 有 8 条警告，Release 有 6 条警告。
- 用完整地图包的 230 张底图逐一模拟 8111 输入。184 张不透明原图全部匹配正确，含幽邃峡谷等 6 张此前漏识别的地图；46 张含透明像素的图按规则拒绝，0 张误配。
- 在原包后追加第 231 张低对比度地图可正确识别。另测补充坐标、同名替换和跨目录重复底图，确认不会沿用已失效的匹配。
- 正式 APK 通过 v3 签名和 16 KiB 对齐检查，应用 ID 和签名证书与 v1.0.0 一致。四项附件的 SHA-256 均已核验。

尚未在手机上覆盖安装正式版，也未连接本局 8111 验收。

## 本地交付附件

| 附件 | 使用方法 |
|---|---|
| `WTMonitorTerminal-1.0.1.apk` | 必选。核对 SHA-256 后安装，可覆盖 v1.0.0。 |
| `maps.zip` | 可选。含 230 个场景，在“设置 → 地图库 → 导入地图 ZIP”直接选择，不解压。 |
| `WTMonitorTerminal-1.0.1-examples.zip` | 可选。先解压，内含连接模板和默认完整配置样例，不提供可用账号。 |
| `wtmonitor-connection.json` | 可选。独立连接模板，无需解压，修改占位字段后再导入。 |
| `SHA256SUMS.txt` | 校验本次发布附件的 SHA-256。 |

8111 与数据链按原设置独立连接。仅在可信网络或可信隧道内使用。不要公开真实连接资料或密钥。

正式应用 ID 为 `com.fishfy.wtmonitorterminal`，`versionCode` 为 `7`。本次版本沿用 v1.0.0 正式签名证书，证书 SHA-256 为 `F7EAE721BED94164FF86D15A0A372C061F98451D18CFB95AAFE609879FEA4EB0`。

## 资源说明

非官方、非商业分发。公开坐标索引及图标源自 [Fish-Fy/WTmonitorTerminal](https://github.com/Fish-Fy/WTmonitorTerminal) 和 [GlaringMarvel 维护的分支](https://github.com/GlaringMarvel/WTmonitorTerminal)，相关软件及资源遵循 [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0/)。地图来源包括 [LivingTheDagor/WtMiniMapPictures](https://github.com/LivingTheDagor/WtMiniMapPictures)。游戏及第三方素材权利归各自权利人，请在授权范围内使用。
