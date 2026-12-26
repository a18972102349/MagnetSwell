# 磁涌 2.1.1 Windows 客户端

Windows x64 本地磁力搜索、下载和流媒体客户端。用户操作说明见「使用说明.txt」。

2.1.1 版可在下载页按 Ctrl + F 筛选名称、哈希或磁链。在「待寻源」查看长时间没有进度的任务，在「异常」重导同一资源以修复损坏的续传记录。手动添加的磁链默认关闭增强寻源。公共 Tracker 和 iTorrents 可看到资源哈希及网络地址，私有资源请使用原站种子。

## 从源码运行

Windows x64、Python 3.13、.NET Framework 4.8 和 Microsoft Edge WebView2 运行时。将源码包解压到可写目录，在目录中打开 PowerShell。

    python -m venv .venv
    .\.venv\Scripts\python.exe -m pip install -r requirements.txt
    .\.venv\Scripts\python.exe build.py
    .\.venv\Scripts\python.exe app/server.py

首次构建从微软 NuGet 下载 Microsoft.Web.WebView2 1.0.4402.50 并检查 SHA-256。离线构建可将对应 nupkg 放在 build.py 同级目录并命名为 webview2.nupkg。build.py 生成图标并调用 Windows 自带 .NET Framework 4.x 编译器编译桌面窗口。Python 后端的运行依赖是 libtorrent。程序使用 Windows DPAPI 保存密钥和收藏，使用本机互斥量避免同一登录会话重复启动。退出时使用界面内的「保存并退出」。

## 打包与验证

    .\.venv\Scripts\python.exe build.py
    .\.venv\Scripts\python.exe -B -m unittest discover -s tests -v
    .\.venv\Scripts\python.exe -B tests/packaged.py

build.py 在 build 目录生成图标和打包中间文件，使用 PyInstaller 生成 dist\MagnetSwell.exe。第三方许可文本随程序打包。发布时可将 EXE 重命名为「MagnetSwell-2.1.1-Windows-x64.exe」。

要验证旧版迁移，可在 tests/packaged.py 命令后依次传入新版和 2.1.0 版 EXE 的路径。测试使用临时数据目录。tests/measure.py 用本地视频测量媒体分片读取耗时，在保留系统缓存的条件下每次清空应用缓存，执行五次全文读取及二十五次跳读，校验每个结果与原件相同。运行命令为

    .\.venv\Scripts\python.exe -B tests/measure.py

tests/packaged.py 启动隔离测试实例。fixture 目录含原创 20 秒静音测试视频和种子。测试只用本机回环传输，不需要公网节点、第三方账号或 FFmpeg。请保留已有样片，重新合成样片需要自行准备 FFmpeg。--preview <临时目录> 仅用于无窗口回环测试。--desktop-preview <临时目录> 可在隔离配置中检查实际窗口。普通用户直接双击程序。

若已安装 Node.js，可额外运行 `node tests/check_merge.cjs`，检查跨站结果顺序、去重、来源和种子选择。运行磁涌本身不需要 Node.js。

## 源码位置

- desktop/Shell.cs 和 Yuhua.cs 实现 WinForms 原生窗口、WebView2、本机单实例唤回与网页磁链确认。雨花阁使用单独的 WebView2 配置文件。它不加入聚合搜索。
- desktop/build_shell.py 仅从 NuGet SDK 中提取两个托管组件、x64 加载器和许可文本。
- app/server.py 提供 127.0.0.1 管理页面、会话检查、媒体 Range 响应和 Windows 启动逻辑。
- app/engine.py 负责 libtorrent 会话、文件选择、续传、停滞重试、分片预读和镜像。
- app/rescue.py 负责磁链清理、公开镜像匹配与按任务授权的 HTTPS 文件列表查询。app/tracker_pool.py 包含可用性抽测通过的公开 Tracker。tests/test_rescue.py 和 tests/test_discovery.py 覆盖权限、哈希、来源保留、旧任务升级及回环传输。
- app/catalog.py 提供内置目录、归档搜索、影音专题、Academic Torrents 和 Torznab。短期缓存仅驻留进程内。
- app/sources_registry.py 汇总站点、设置与自定义接口。新增一个站点需要在对应模块提供 SOURCES、DETAILS 和 search，密钥只在服务端解密，由相应的接口使用。
- app/sources_yuhua.py 处理该网页入口及关键词编码。
- app/sources_more.py、app/sources_zh.py 和 app/sources_world.py 适配各站点的 HTML、RSS 和 JSON 格式，并对部分固定窗口与游标分页做短期缓存。
- app/sources_library.py 提供 Kiwix、LinuxTracker、用户 RSS、Atom 和 JSON 适配器。Page.more 表示是否可以继续翻页。
- app/sources_open.py 按目录读取国内镜像及海外开源项目的发布信息，半小时内重复查询可在本机筛选。
- app/cloud.py 封装可选的 Real-Debrid 请求。上线前请使用自己的有效账户确认权限和服务可用性。
- tests/test_source_manager.py 与 tests/test_sites_*.py 核验各站点的离线响应样例、分页、来源隔离与配置保存。测试不访问公开站点。网页结构、接口和地址可能随时间变更。
- app/index.html、app/app.js、app/style.css 和 app/logo.svg 是本地界面资源，不依赖外部 CDN。
