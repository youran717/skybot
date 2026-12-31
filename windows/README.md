# SkyBOT Windows 免安装版源码

交付：`~/workspace/your_files/skybot-windows-0.6.6.exe`（单文件 24MB，GUI 子系统，带图标）
示例 AstrBot 插件：`~/workspace/your_files/skybot-astrbot-demo-plugin.zip`
（源码在 `examples/astrbot_plugin_skybot_demo/`）

## 结构
- `launcher/launcher.c`：C 启动器，zig cc 交叉编译 x86_64-windows-gnu。
  exe 尾部附加 stored zip payload（runtime/ = Python 3.12.8 embeddable，
  app/ = 应用代码）。首次运行解压到 exe 同目录 `skybot-data`，版本标记
  `skybot-data/.version` 一致则跳过解压；更新 exe 只覆盖 runtime/app，
  不动 config/插件/知识库。拉起 `runtime\pythonw.exe app\main.py`。
- `app/main.py`：核心（配置/AI 管线/插件/知识库/任务/pip/统计）+ 控制台服务，
  Edge `--app` 窗口打开，没有 Edge 用默认浏览器。控制台端口统一默认 7493（旧配置 7473/6185/6199 启动时自动迁 7493，手填旧口拦截；避开 AstrBot 的 6185/6199），被占自动顺延；QQ 个人号从 7493 起分配空位、避开控制台，首个实际是 7494；
  已在运行时双击只打开已有控制台。
- `app/platforms.py`：六平台（微信 ClawBot iLink 扫码、QQ 个人号 OneBot v11
  反向监听+正向连接、QQ 官方网关、Discord Gateway、Telegram 长轮询、
  Matrix /sync），协议照安卓版源码移植，纯标准库含自写 WebSocket。
- `app/api.py`：本机 HTTP 接口；不要登录密码、只绑本机 127.0.0.1；密钥接口脱敏、日志脱敏。
- `app/pluginapi.py`：插件 API。SkyBOT 原生格式（Star/command/keyword/on_message）
  不变；同时注入 `astrbot.api.*` 兼容模块（Star/register/Context、
  filter.command/command_group/regex/event_message_type/on_llm_request 等、
  AstrMessageEvent、MessageChain/Plain/Image 等、AstrBotConfig、logger）。
  只兼容基础指令/消息/配置，AstrBot 深度 API 是占位实现。
- `app/astrbot_compat.py`：AstrBot 插件包识别（metadata.yaml 子集解析、
  `_conf_schema.json` 默认值/校验、pages 面板发现与静态托管防穿越、bridge 注入）。
- `ui_template.html` + `preview.css`（取自桌面预览）+ `ui.js` → 构建时拼成 `app/ui.html`，
  左菜单右内容十页。
- `vendor/`：python-3.12.8-embed-amd64.zip、pip wheel（运行时首次 pip 时解到
  skybot-data/pipboot）、nayuki qrcodegen.py（MIT，微信二维码 SVG）。
- `build.py`：拼 UI、组 payload、zig 编译、附加 payload；同时产 Linux 版
  启动器 `launcher/skybot-test-linux` 测解压逻辑。
- `test_plugin_compat.py` / `test_astrbot_io.py`：本地自动化测试。

## 插件（0.2.4-test 起）
- 插件市场双切换（0.5.1）：SkyBOT 市场（GitHub 搜索 `topic:skybot-plugin`）
  与 AstrBot 官方市场（索引 `https://cloud.astrbot.app/api/v1/market/plugins.json`，
  失败回退官方插件集合仓库/jsDelivr；系统设置里 `marketUrl` 可换索引 URL）
  可切换，切换状态记住；列表显示名称/作者/简介/星标，可搜索，安装走同一套
  导入逻辑（AstrBot 优先下市场 zip，没有就下仓库源码）。
- 也可填链接导入：插件页「填链接导入」填 GitHub 仓库
  （先下最新 Release 的 zip，没有就下仓库源码 zip）或直接 zip 链接；
  也可从文件安装。SkyBOT（plugin.json）与 AstrBot
  （metadata.yaml + main.py，根目录或一层目录）两种 zip 都认。
- `requirements.txt` / `dependencies` 依赖导入时自动 pip 装到
  `skybot-data/pylibs`，装不上只提示、去 pip 页手动装。
- 扩展面板：插件带 `pages/<page>/index.html` 或 metadata 的
  `views`/`pages` 声明，卡片上才显示「扩展面板」入口，没带不显示。
  面板在控制台 iframe 里打开，服务端只托管该插件 `pages/` 目录
  （路径穿越拦截），注入 `window.SkyBotPluginPage` /
  `window.AstrBotPluginPage` bridge：`getConfig()` / `setConfig(cfg)` /
  `api(path, opts)` / `fetch(path, opts)` / `pluginId` / `page`。
- 配置表单：带 `_conf_schema.json` 的插件卡片显示「配置」，按 schema 生成
  表单（string/text/int/float/bool/options 下拉/list/dict/template_list JSON/
  object 嵌套/file 路径），保存校验后写入插件 config 并同步到运行中实例的
  `self.config`；插件里 `self.config.save_config()` 也能落盘。

## 重新打包
```bash
cd ~/workspace/skybot-windows && python3 build.py
python3 test_plugin_compat.py && python3 test_astrbot_io.py
```

## 0.6.6

修表情包管理器加载失败 AttributeError: 'function' object has no attribute 'command'：安卓指令组装饰器返回普通函数没挂 .command，@meme_manager.command 子指令注册崩；组函数补 .command/.group 嵌套与 alias，filter 钩子接受 priority 参数，ComponentType/ResultContentType/MessageType 枚举与 star_handlers_registry 补齐；Linux/Windows 插件改包式加载，相对导入可用。拿真实表情包管理器 v5.6.0 本地三端加载成功（安卓纯标准库 43 个处理器、89 条 Web API，Linux/Windows 28 个处理器），面板 packs 接口返回 200。三端同步 0.6.6。

## 0.6.4

修插件加载失败 ValueError: pydantic_core.__spec__ is None：手工注册的替身/兼容模块（pydantic/pydantic_core/yaml/mcp/faiss/quart/werkzeug/PIL 与 astrbot.*、skybot）统一补正规 ModuleSpec，插件调 importlib.util.find_spec 不再整插件加载失败。三端同步 0.6.4。

## 0.6.3

补齐 AstrBot 全部依赖模块：对照 AstrBot 源码目录树注册 astrbot.* 全部 739 个子模块（含 astrbot.core.agent），清单外新模块按需生成兼容层，不再因 No module named astrbot.core.xxx 整插件加载失败；已知类映射真实现，未知类可继承/可当装饰器/可作异常降级。yaml/pydantic/mcp/faiss/quart/PIL 替身三端齐全，常用第三方库装不上时占位不崩插件。三端同步 0.6.3。

## 0.6.2

大退应用不删插件：插件、依赖与配置都在持久目录并同步落盘，划掉后台/强行停止都不清；安装中途被杀留下的隐藏备份启动自动恢复；插件数据目录与安装目录分开（plugin-data），更新/重装保留运行时数据。三端同步 0.6.2。

## 0.6.0

Linux/Windows 网页扩展面板 bridge 改为注入 <head> 最前面（页面 head 脚本运行前就绪），修 window.AstrBotPluginPage.ready 未定义报错，面板地址加防缓存参数；插件安装取消后自动删除本次已装数据（插件目录、配置、本次新装依赖），更新旧插件时取消恢复旧版。三端同步 0.6.0。

## 0.5.9

安卓依赖替身与面板 bridge 注入修复，Windows 本版仅同步版本号。

## 0.5.8
- Windows 版不要登录密码：不生成初始密码、控制台打开直接用、只绑本机 127.0.0.1（局域网访问已关）；只有 Linux/Termux 网页保留登录。

## 0.5.6
- 控制台照 AstrBot 重排（电脑左栏分组、手机抽屉）；终端启动后全部机器人自动连接，网页不再单独启停全局。

## 0.5.1
- 版本号 0.5.6；控制台端口统一 7493 不变，QQ 个人号从 7493 起分配
  （避开控制台首个 7494）。
- 内存/存储显示 GB 一位小数（系统状态/总览/数据页；MB 只留包大小与下载速度）。
- 应用内下载更新：检查更新后在控制台内下载 exe 到
  `skybot-data/updates/` 带进度（MB/速度），Release 有 sha256 digest 时校验，
  下载完提示退出后覆盖旧 exe 重启，不跳外部浏览器。

## 已知未做
- 语音回复开关只是配置项，未接 TTS/ASR；识图未做，生图走 media 提供商
  `/images/generations`（/画图 指令）。
- 无系统托盘（浏览器 app 窗口形态）；关窗口不退出，退出在系统设置危险区。
- 插件同进程加载（安卓版独立进程），超时 10 秒跳过但线程无法强杀。
- AstrBot 兼容只覆盖基础指令/消息组件/配置/面板；平台适配、Provider、
  工具调用、WebUI 后端路由等深度 API 未实现（占位不崩导入）。
- 未真机 Windows 验证：embeddable Python 的 ._pth 路径、Edge app 窗口、
  开机自启注册表、中文路径都只做了代码层处理。

## Windows 安装与卸载（1.0.0 setup fix2 起）

安装窗口选目录（默认 `%LOCALAPPDATA%\Programs\SkyBOT`），装完写卸载注册表
`HKCU\Software\Microsoft\Windows\CurrentVersion\Uninstall\SkyBOT`，Windows
设置「应用」里能找到 SkyBOT 并卸载；开始菜单也有「卸载 SkyBOT」。
卸载会删安装目录（含 skybot-data 数据）、快捷方式和卸载记录，先关 SkyBOT 窗口。

手动卸载（旧版没写注册表、设置里找不到时）：关 SkyBOT，任务管理器结束
pythonw.exe，删除安装文件夹（默认 `%LOCALAPPDATA%\Programs\SkyBOT`，
在资源管理器地址栏粘贴这个路径回车），再删桌面/开始菜单 SkyBOT 快捷方式。

打不开排查：窗口依赖 Microsoft Edge WebView2 Runtime（Win11 自带）；
日志在安装目录 `skybot-data\logs\launcher.log` 和 `launcher-python.log`。
