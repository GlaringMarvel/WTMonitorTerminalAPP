# 战雷战术终端 Android v1.0.0

首个正式签名版，适用于 **Android 11 及以上**。支持游戏电脑 8111 与数据链 v2 独立连接、战术地图、玩家列表、离线地图库和个人配置迁移。未配置网络也可以启动。

## 需要下载哪些文件？

| 附件 | 使用方法 |
|---|---|
| `WTMonitorTerminal-1.0.0.apk` | 必选。核对摘要后，在手机上打开并安装。 |
| `maps.zip` | 可选。含 230 个场景。在“设置 → 地图库 → 导入地图 ZIP”直接选择，**不解压**，核对后确认。 |
| `WTMonitorTerminal-1.0.0-examples.zip` | 可选。**先解压**。内含连接模板、默认完整配置样例和说明，不含可用账号。 |
| `wtmonitor-connection.json` | 独立连接模板，无需解压。与示例 ZIP 中的连接模板相同，二选一即可。 |
| `SHA256SUMS.txt` | 对照前四个文件的 SHA-256。Windows 可用 `Get-FileHash .\WTMonitorTerminal-1.0.0.apk`。 |

## 首次启动

- **只用 8111**：在“设置 → 游戏电脑 · 8111”保存电脑地址，再到“设置 → 地图设置”关闭“完全数据链绘制”。进入战局后查看地图。
- **使用数据链**：在“设置 → 连接与网络状态”手填获授权的资料，或将 `wtmonitor-connection.json` 中的地址、端口和全零密钥换成自己的资料，再选择“导入安卓连接资料”。确认后点“手动连接”。不要导入默认完整配置来联网，它会重置个人设置。
- **从调试版迁移**：两个版本可共存，无法覆盖安装。先从旧版“设置 → 配置管理”私下导出完整配置，再到正式版导入。地图需另行导入，确认可用后再卸载旧版。

详细步骤见本版本源码根目录的《首次使用》。仅在可信网络或可信隧道内使用。8111 与数据链为明文传输，真实连接文件含密钥，请勿上传或贴入问题反馈。

正式应用 ID：`com.fishfy.wtmonitorterminal`，`versionCode`：`6`。首版签名证书 SHA-256（不是文件摘要）：`F7EAE721BED94164FF86D15A0A372C061F98451D18CFB95AAFE609879FEA4EB0`。

## 资源说明

非官方、非商业分发。公开坐标索引及图标源自 [Fish-Fy/WTmonitorTerminal](https://github.com/Fish-Fy/WTmonitorTerminal) 和 [GlaringMarvel 维护的分支](https://github.com/GlaringMarvel/WTmonitorTerminal)，相关软件及资源遵循 [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0/)。地图来源包括 [LivingTheDagor/WtMiniMapPictures](https://github.com/LivingTheDagor/WtMiniMapPictures)。游戏及第三方素材权利归各自权利人，请在授权范围内使用。
