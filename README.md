# 磁涌 MagnetSwell

在 Android 手机上或 Windows 电脑上搜索磁链、比较来源、选择文件并边下边播。两个客户端均可独立运行，任务保存在各自设备上。

| 平台 | 安装包 | 说明与源码 |
| --- | --- | --- |
| Android 9 及以上 | **[下载安卓 APK](https://github.com/a18972102349/MagnetSwell/releases/download/v2.1.1/MagnetSwell-2.1.1-Android.apk)** | [手机使用说明与源码](android/) · [发行记录与校验值](https://github.com/a18972102349/MagnetSwell/releases/tag/v2.1.1) |
| Windows 10 / 11 x64 | **[下载 Windows EXE](https://github.com/a18972102349/MagnetSwell/releases/download/v2.1.1/MagnetSwell-2.1.1-Windows-x64.exe)** | [使用说明](使用说明.txt) · [构建与测试](BUILD.md) · [观看 2.0 宣传片](https://github.com/a18972102349/MagnetSwell/releases/download/v2.0.0/MagnetSwell-2.0.mp4) |

## 2.1.1 下载与续传更新

- **找任务**。两端都能按名称或哈希查找，进度变化时保留按钮和列表位置。Windows 下载管理支持 Ctrl + F 和「待寻源」筛选。
- **修复旧任务**。Windows 提示续传记录损坏时，可在「异常」里重新导入同一资源，沿用原目录和文件选择。磁链指定的文件编号不存在时，点「重新选文件」，应用选择后再继续。
- **保存进度**。Windows 退出时会对照已验证的分片数检查续传记录，写入滞后时会重试保存，减少重启后进度回退。
- **管理手机队列**。Android 支持批量继续，自动跳过待选文件和异常任务。全部暂停会取消尚未入队的种子读取。传输状态异步更新，写盘完成后再标为已完成。
- **原站超时**。内置的七个示例有固定资源哈希，种子站连接失败时可以使用对应磁链继续找节点。

手动粘贴磁链时，增强寻源默认关闭。内置公开索引的磁链默认勾选，可在添加前取消。公共 Tracker 和 iTorrents 可见资源哈希和 IP 地址。私有资源请使用原站提供的种子文件。

从旧版升级时，Windows 请先保存并退出，Android 请直接覆盖安装，避免卸载清除未导出的文件。

[升级与下载排查](升级与下载说明.txt) · [双端源码包（含安卓依赖）](https://github.com/a18972102349/MagnetSwell/releases/download/v2.1.1/MagnetSwell-2.1.1-Source.zip) · [SHA-256 校验值](https://github.com/a18972102349/MagnetSwell/releases/download/v2.1.1/SHA256SUMS.txt)

## Android 手机版

<p>
  <img src="docs/android-home.png" alt="安卓首页与搜索" width="23%">
  <img src="docs/android-sites.png" alt="站点选择与雨花阁入口" width="23%">
  <img src="docs/android-downloads.png" alt="下载任务管理" width="23%">
  <img src="docs/android-player.png" alt="直链与本地视频播放" width="23%">
</p>

以上为 Android 15 框架测试环境渲染的界面。手机端支持 44 个聚合来源，默认启用 15 个。雨花阁通过系统浏览器打开，遇到站内验证可在浏览器中完成。

下载 APK 后在手机文件管理器中打开。可以先搜索 `Ubuntu`，或点首页开放短片的播放图标试播。下载完成后，在「查看 / 导出文件」中选择「另存到手机」。卸载应用前请先导出需要保留的文件。

## Windows 桌面版

![磁涌 2.0 Windows 客户端](docs/cover.png)

### 快速开始

1. 使用 Windows 10 或 11 x64，需有 .NET Framework 4.8 和 [Microsoft Edge WebView2 运行时](https://developer.microsoft.com/microsoft-edge/webview2/)。若旧版仍在运行，先在旧版中点「退出程序 → 保存并退出」。
2. 从 [v2.1.1 发行页](https://github.com/a18972102349/MagnetSwell/releases/tag/v2.1.1) 下载并打开 `MagnetSwell-2.1.1-Windows-x64.exe`。客户端未做数字签名，无需安装 Python。
3. 按 **Ctrl + K** 搜索 `Ubuntu`，或点「新建任务」粘贴磁力链接、BT 哈希或种子网址。也可直接拖入 `.torrent` 文件。
4. 点「下载」并确认任务。获取种子信息后，可在「下载管理 → 详情」中选择文件。最小化可继续下载，关闭窗口会保存进度并退出。

### 搜索哪些站点

打开左侧「磁力网站」可以查看 **45 个入口**。其中 **44 个网站和目录**支持聚合检索，全新配置默认开启 **16 个**。首页的站名可直接切换到单站搜索。相同磁链哈希或相同地址会合并显示，点「查看明细」可检查或重试各站请求。

**雨花阁**是另一个独立网页入口。点击后打开单独窗口，可能需要站内验证。可以复制磁链，再点「从剪贴板导入磁链」预览任务。该站不参与自动查询。

可在「管理来源」添加 Torznab、RSS、Atom 或 JSON 接口。完整站点清单、示例关键词及自定义接口格式见[使用说明](使用说明.txt)。

### 下载与播放

- **冷门资源**可按做种人数排序，并在下载停滞时重新查找节点。公开任务可补充 Tracker 或指向相同文件的 Web Seed。若所有可用来源都缺少同一分片，下载仍需等待完整来源上线。
- **边下边播**会优先下载播放位置附近的分片。支持续播、倍速和本地 SRT、WebVTT 字幕。播放效果取决于可用分片、网络和解码支持。
- **云播放**支持可访问的音视频直链。可选的磁力云播需要自己的 Real-Debrid 账户与令牌，可能涉及付费。主动提交时会向服务商发送资源哈希。

## 隐私与许可

联网检索会把关键词发给选中的搜索接口。BT 节点和 Tracker 可见连接地址，下载时可能向其他节点分享已取得的分片。Windows 版将数据保存在 `%LOCALAPPDATA%\MagnetSwell`，Android 版使用应用专属目录。提交问题时请勿附上数据目录、密钥或带私人凭据的链接。

磁涌不托管搜索结果。请只下载、播放和分享有权使用的内容。第三方站点的可用性由各站维护。依赖组件的许可见 [Windows 第三方许可](第三方许可.txt) 和 [Android 第三方许可](android/assets/NOTICE.txt)，仅适用于相应组件。项目自身尚未指定开源许可证。
