# Sky Bot

Sky Bot 是一个开源 AI 机器人框架，有安卓版、Windows 版和 Linux/Termux 版。打开就能连接微信、QQ 和模型接口，不需要先装 Docker 或一整套服务器环境。

当前版本：**0.6.5**（正式版，安卓 + Windows + Linux/Termux）

官网：https://youran717.github.io/skybot/

0.6.5 正式版：修表情包管理器加载失败 AttributeError: 'function' object has no attribute 'command'：安卓指令组装饰器返回普通函数没挂 .command，@meme_manager.command 子指令注册崩；组函数补 .command/.group 嵌套与 alias，filter 钩子接受 priority 参数，ComponentType/ResultContentType/MessageType 枚举与 star_handlers_registry 补齐；Linux/Windows 插件改包式加载，相对导入可用。拿真实表情包管理器 v5.6.0 本地三端加载成功（安卓纯标准库 43 个处理器、89 条 Web API，Linux/Windows 28 个处理器），面板 packs 接口返回 200。三端同步 0.6.5。

0.6.4 正式版：修插件加载失败 ValueError: pydantic_core.__spec__ is None：手工注册的替身/兼容模块（pydantic/pydantic_core/yaml/mcp/faiss/quart/werkzeug/PIL 与 astrbot.*、skybot）统一补正规 ModuleSpec，插件调 importlib.util.find_spec 不再整插件加载失败。三端同步 0.6.4。

0.6.3 正式版：补齐 AstrBot 全部依赖模块：对照 AstrBot 源码目录树注册 astrbot.* 全部 739 个子模块（含 astrbot.core.agent），清单外新模块按需生成兼容层，不再因 No module named astrbot.core.xxx 整插件加载失败；已知类映射真实现，未知类可继承/可当装饰器/可作异常降级。yaml/pydantic/mcp/faiss/quart/PIL 替身三端齐全，常用第三方库装不上时占位不崩插件。三端同步 0.6.3。

0.6.0 正式版：Linux/Windows 网页扩展面板 bridge 改为注入 <head> 最前面（页面 head 脚本运行前就绪），修 window.AstrBotPluginPage.ready 未定义报错，面板地址加防缓存参数；插件安装取消后自动删除本次已装数据（插件目录、配置、本次新装依赖），更新旧插件时取消恢复旧版。三端同步 0.6.0。

0.5.9 正式版：安卓插件依赖 pydantic/pydantic-core/PyYAML/mcp 预置纯 Python 替身（装插件不再 pip 下载这几个），扩展面板 bridge 页面脚本运行前注入修 ready 报错；Linux/Windows 仅同步版本号。三端同步 0.5.9。

0.5.8 正式版：安卓和 Windows 版不要登录密码，打开直接用（Windows 控制台只绑本机 127.0.0.1）；只有 Linux/Termux 网页保留 AstrBot 式登录（固定用户名 skybot，随机初始密码看终端，登录一次长会话 30 天，进去设置自己的密码）。三端同步 0.5.8。

0.5.6 正式版：插件安装实时进度（下载/解压/pip 依赖进度条 + 日志流，三端），装完市场显示已安装不可点；依赖逐个自动下载，无轮子/重编译库（如 faiss-cpu）跳过降级并给 faiss 纯 Python 替身，没声明的常用库扫 import 自动补（如 mcp）；补 AstrBot 插件兼容 API（@filter.llm_tool 真注册并接入 AI 工具调用、add_llm_tools、Context 主动发消息/llm_generate、更多事件钩子）；AstrBot 式登录页（0.5.8 起只有 Linux/Termux 网页保留）；带扩展面板且已启用的插件在抽屉扩展区显示插件名，点进面板。三端同步 0.5.6。

0.5.1 正式版：安卓开机自启动（系统设置「运行与保活」开关，默认关，打开后重启自动拉起并引导放行系统自启动权限）；插件市场双切换（SkyBOT 市场 GitHub topic：skybot-plugin / AstrBot 官方市场，切换状态记住，AstrBot 索引 URL 可配置、默认官方源）；内存/存储显示 GB 一位小数；应用内下载更新带进度、sha256 有校验值时校验（安卓下载完弹系统安装，Windows/Linux 下载到 skybot-data/updates 后提示覆盖重启），不跳外部浏览器。QQ 个人号端口统一 7493 起分配不变（避开 6185/6199/7473/7474）。

0.5.0 正式版：版本号由 0.2.5 测试版升为 0.5.0，QQ 个人号端口统一 7493 起分配，其余功能与 0.2.5 测试版一致。

> Sky Bot 还在早期阶段。核心连接和界面已经能跑，但不同手机、微信/QQ 账号状态和模型接口都可能影响实际效果。重要账号请先用小号测试。

## 功能

- **微信 ClawBot 扫码连接**：在 App 内显示二维码，扫码确认后保存本机登录态并长轮询收消息。
- **QQ 个人号连接（兼容 OneBot v11 协议）**：Sky Bot 不是 OneBot，只是适配 OneBot v11 协议；支持反向 WebSocket 和正向 WebSocket，可对接 LLBot / NapCat 等实现了 OneBot v11 的程序。
- **QQ 官方 Bot**：手动填写 AppID / AppSecret，支持官方机器人身份；与 QQ 个人号连接可同时开启，并带防重复回复。
- **模型接口**：OpenAI 兼容接口、主备模型、获取模型列表、试聊、Token 用量统计。
- **人设与记忆**：人设、回复风格、长期记忆、配置方案和基础访问控制。
- **Python 插件**：解释器已内置（官方 CPython 3.14，arm64），插件包为 `plugin.json` + `main.py` 的 zip；支持本地 zip 导入、GitHub 仓库 / Release 安装和插件市场 `index.json`。
- **内置扩展**：只留必要的 AI 聊天、指令帮助、关键词回复、提醒、群欢迎、防刷屏、敏感词拦截；未完成的能力会在界面里标明计划，不冒充已实现。
- **个性化**：机器人名字和头像可上传切换，主题色、浅色 / 深色 / 跟随系统、字体大小等可调。
- **安卓保活**：前台服务、唤醒锁、悬浮窗小球、通知和忽略电池优化引导，降低后台被杀概率；开机自启动开关默认关，打开后重启手机自动拉起机器人并恢复连接（需在系统设置里放行自启动，如 vivo：设置 → 应用 → Sky Bot → 自启动 / 后台高耗电）。
- **首次设置**：启动页、功能介绍（安卓不要登录密码，打开直接用）。
- **插件扩展面板 + AstrBot 插件适配**（0.2.4 新增）：插件带 `pages/<页>/index.html` 才显示面板入口；`_conf_schema.json` 渲染配置表单；AstrBot 插件（metadata.yaml+main.py）填链接导入运行基础指令。插件市场可切换 SkyBOT 市场（topic `skybot-plugin`）与 AstrBot 官方市场。
- **AstrBot 配置导入 / 导出**（0.2.3 新增，三端同一口径）：可导入 AstrBot 的 `cmd_config.json`（提供商、人格、平台连接），也可导出成 AstrBot 能认的格式；导出默认脱敏不带密钥，导入的机器人一律先禁用，避免和正在跑的 AstrBot 抢同一账号。
- **Windows 免安装版**：单文件 `skybot-windows-0.6.5.exe`（约 24MB），双击运行，首次在 exe 同目录生成 `skybot-data` 数据文件夹；控制台用 Edge 应用窗口打开（没有 Edge 用默认浏览器），控制台端口统一默认 7493（避开 AstrBot 的 6185/6199 和旧端口 7473/7474，旧配置自动迁移），被占自动顺延；QQ 个人号 WS 端口从 7493 起分配空位（安卓首个 7493，Windows 避开控制台首个 7494）。源码在 [`windows/`](windows/)。
- **Linux/Termux 版**：`skybot-linux-0.6.5.tar.gz`（约 137KB，纯标准库 Python 3.9+），终端启动显示字符云朵 logo + SKYBOT 大字，控制台端口 7493，浏览器打开 `http://127.0.0.1:7493`；数据在程序同目录 `skybot-data/`。一条命令安装见下方。源码在 [`linux/`](linux/)。

## 安装

安装包在 [GitHub Releases](https://github.com/youran717/skybot/releases) 发布：

- **安卓**：`skybot-0.6.5.apk`，需要安卓 8.0（API 26）或更高版本、arm64 设备。
- **Windows**：`skybot-windows-0.6.5.exe`，免安装，双击运行；数据在 exe 同目录 `skybot-data/`，更新 exe 不动里面的配置、插件和知识库。关窗口不退出，退出在系统设置危险区。
- **Linux**：`curl -fsSL https://raw.githubusercontent.com/youran717/skybot/main/linux/install.sh | sh`，装到 `~/skybot` 并生成 `skybot` 命令。
- **Termux**：`pkg install -y curl && curl -fsSL https://raw.githubusercontent.com/youran717/skybot/main/linux/install.sh | sh`，启动后手机浏览器打开 `http://127.0.0.1:7493`。

第一次打开时：

1. 看完介绍页直接进入（安卓和 Windows 不要登录密码；Linux/Termux 网页用固定用户名 skybot 加终端里的初始密码登录，进去设置自己的密码）。
2. 阅读并勾选隐私协议、使用协议和开源协议（MIT）。
3. 在抽屉「机器人」里新建并连接微信 ClawBot、QQ 个人号（兼容 OneBot v11 协议）、QQ 官方 Bot 或 Discord Bot。
4. 在「模型提供商」里选一家官方预置或自定义，填写密钥和模型名；在「配置文件」里选人设和模型并绑定机器人。
5. 回到总览点「启动」（手动启动，进 App 不自动运行）。

管理员账号只保存在本机，用于 App 锁和敏感设置确认，不是云端账号。忘记密码时需要按 App 内提示处理，开发者无法替你找回。

## 从源码构建

### 安卓

需要 JDK 11+ 和 Android SDK（build-tools + platforms）。

```bash
export ANDROID_SDK=/path/to/android-sdk
./build.sh
```

默认生成：

- `youranbot-v2.apk`（可用 OUT_APK 改名）

构建需要内嵌 CPython 运行时文件（`lib/arm64-v8a/*.so`、`assets/python-stdlib.zip` 等二进制），这些大文件不进 Git 仓库；缺失时 App 本体可构建，但 Python 插件无法运行。示例 Python 插件在 `examples/hello-python/`。

不设置签名环境变量时，脚本会生成 debug 签名包，仅供测试，不能覆盖正式签名版。正式签名请通过环境变量传入自己的 keystore，**不要把 keystore 或密码提交到仓库**：

```bash
export YOURANBOT_KEYSTORE=/path/to/your.keystore
export YOURANBOT_KEY_ALIAS=skybot
export YOURANBOT_KEYSTORE_PASS='your-password'
export YOURANBOT_KEY_PASS='your-password'
./build.sh
```

### Windows

源码在 [`windows/`](windows/)（Python 应用 + C 启动器）。重新打包需要 zig 交叉编译器，以及自备 `windows/vendor/python-3.12.8-embed-amd64.zip`（官方 Python 3.12.8 embeddable）和 pip wheel——这些大二进制不进 Git 仓库：

```bash
cd windows
ZIG=/path/to/zig python3 build.py
```

默认生成 `windows/skybot-windows-0.6.5.exe`（可用 `OUT_EXE` 改路径）。详见 [`windows/README.md`](windows/README.md)。

### Linux / Termux

源码在 [`linux/`](linux/)（纯标准库 Python，无大二进制依赖）。打包：

```bash
cd linux
python3 build.py
```

生成 `skybot-linux-0.6.5.tar.gz`。详见 [`linux/README.md`](linux/README.md)。

## Python 插件开发

插件用 Python 编写，`plugin.json` + `main.py` 打成 zip 包后由 App 加载，解释器已内置不用编译。

- 示例插件：[`examples/hello-python/`](examples/hello-python/)
- 开发说明：[`docs/python-plugin.md`](docs/python-plugin.md)
- 插件市场格式：[`docs/plugin-market.md`](docs/plugin-market.md)

命名规范：GitHub 仓库名 `skybot-plugin-xxxx`（全小写连字符，如 `skybot-plugin-weather`）并加 Topic `skybot-plugin`；插件包文件名 `skybot-plugin-xxxx-版本号.zip`，包内 `plugin.json` + `main.py`；`plugin.json` 的 `id` 写 `xxxx`（小写字母数字连字符），`name` 写中文显示名。

发布插件时把插件包上传到 GitHub Release：App 内插件市场打开时会请求 GitHub 公开 API 搜索 `topic:skybot-plugin` 的仓库（无需登录），用户点安装即走 Release 里的 `skybot-plugin-*.zip` 资产。也可以手动填仓库链接，或把插件条目写进市场 `index.json`。不符合命名规范会中文提示，确认后仍可安装，不硬拦自用插件。

**安全提醒：Python 插件跑在独立进程里，但安装插件仍等于在本机运行作者代码。权限声明只是提示，不是安全沙箱。只安装你信任来源的插件。**

## 风险说明

- 微信、QQ 平台规则可能变化。正常聊天、低频回复风险较低；群发广告、刷屏、骚扰、绕限制或插件乱发消息，仍可能被平台限制或封号。任何连接方式都不能保证绝对不封号。
- 同一个微信号不要同时在多个 Bot 程序里抢连；测试 Sky Bot 前，先停掉其他程序里对应的微信适配器。
- QQ 官方 Bot 受腾讯官方接口、IP 白名单和群权限限制；通常只能加入自己是群主的群，群聊多为 @ 触发。
- 模型接口密钥、QQ AppSecret、微信登录态等只保存在 App 私有存储。不要把这些内容发到聊天、截图或公开仓库里。
- 悬浮窗、唤醒锁和前台服务只能降低安卓杀后台概率。厂商系统仍可能在极端省电或内存不足时杀掉进程。
- 备份文件可能包含配置和登录相关数据。导出后请妥善保管，不要公开分享。

## 项目结构

```text
AndroidManifest.xml
build.sh
logo.png
res/                  安卓资源、图标和主题
src/                  Sky Bot Java 源码（安卓主体，含 AstrBotIO 导入导出）
windows/              Windows 版源码（app/ Python 应用、launcher/ C 启动器、build.py 打包）
linux/                Linux/Termux 版源码（app/ Python 应用、install.sh 一条命令安装、build.py 打包）
docs/                 官网（index.html / plugin.html，GitHub Pages）+ 插件开发和市场格式说明
examples/hello-python/ Python 示例插件
assets/skybot_host.py Python 插件宿主
native/launcher.c     CPython 启动器源码
```

官网：https://youran717.github.io/skybot/（由 `docs/` 发布）

## 许可证

Sky Bot 以 [MIT License](LICENSE) 开源。

仓库内包含 Project Nayuki 的 QR Code generator library（MIT License），其版权与许可声明保留在对应源码文件头中。
