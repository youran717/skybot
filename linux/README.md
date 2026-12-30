# SkyBOT Linux / Termux 版 0.6.6

和 Windows 版、安卓版功能对齐的 SkyBOT：六个平台（微信 ClawBot 扫码、
QQ 个人号 OneBot v11、QQ 官方、Discord、Telegram、Matrix）、插件
（SkyBOT 原生格式 + AstrBot 插件兼容）、知识库、未来任务、pip 装库。
纯 Python 标准库，不用装任何第三方依赖，Python 3.9 以上即可。

> 版本口径：Linux / Termux、Windows、安卓三端同步递增，当前统一 **0.6.6**。

0.6.6：修表情包管理器加载失败 AttributeError: 'function' object has no attribute 'command'：安卓指令组装饰器返回普通函数没挂 .command，@meme_manager.command 子指令注册崩；组函数补 .command/.group 嵌套与 alias，filter 钩子接受 priority 参数，ComponentType/ResultContentType/MessageType 枚举与 star_handlers_registry 补齐；Linux/Windows 插件改包式加载，相对导入可用。拿真实表情包管理器 v5.6.0 本地三端加载成功（安卓纯标准库 43 个处理器、89 条 Web API，Linux/Windows 28 个处理器），面板 packs 接口返回 200。三端同步 0.6.6。

0.6.4：修插件加载失败 ValueError: pydantic_core.__spec__ is None：手工注册的替身/兼容模块（pydantic/pydantic_core/yaml/mcp/faiss/quart/werkzeug/PIL 与 astrbot.*、skybot）统一补正规 ModuleSpec，插件调 importlib.util.find_spec 不再整插件加载失败。三端同步 0.6.4。

0.6.3：补齐 AstrBot 全部依赖模块：对照 AstrBot 源码目录树注册 astrbot.* 全部 739 个子模块（含 astrbot.core.agent），清单外新模块按需生成兼容层，不再因 No module named astrbot.core.xxx 整插件加载失败；已知类映射真实现，未知类可继承/可当装饰器/可作异常降级。yaml/pydantic/mcp/faiss/quart/PIL 替身三端齐全，常用第三方库装不上时占位不崩插件。三端同步 0.6.3。

0.6.0：Linux/Windows 网页扩展面板 bridge 改为注入 <head> 最前面（页面 head 脚本运行前就绪），修 window.AstrBotPluginPage.ready 未定义报错，面板地址加防缓存参数；插件安装取消后自动删除本次已装数据（插件目录、配置、本次新装依赖），更新旧插件时取消恢复旧版。三端同步 0.6.0。
> 插件市场双切换（SkyBOT / AstrBot）、内存存储 GB 显示、应用内下载更新、
> 控制台端口 7493，三端同一口径；安卓和 Windows 由另一路同步，本目录只管 Linux 版。

启动后终端会打印纯字符云朵 + SKYBOT 大字横幅（浅蓝/白色，无图片无蓝底），
控制台地址默认 **http://127.0.0.1:7493**，只打印地址、不强开浏览器，
自己用浏览器打开即可。网页需要登录：固定用户名 skybot，随机初始密码在终端日志里看，登录一次保留 30 天，进去设置自己的密码（安卓和 Windows 版不要密码，只有 Linux/Termux 网页要）。控制台界面适配电脑和手机：窄屏菜单变顶部横向条、
卡片堆叠。

## 一条命令安装

### Termux（安卓手机）

先在 Termux 里装好 curl（只需要一次），然后一条命令：

```bash
pkg install -y curl && curl -fsSL https://raw.githubusercontent.com/youran717/skybot/main/linux/install.sh | sh
```

脚本会检测 Python，没装就自动 `pkg install python`，然后把程序装到
`~/skybot` 并生成 `skybot` 启动命令（放 `$PREFIX/bin`）。

### Linux（电脑 / 服务器）

```bash
curl -fsSL https://raw.githubusercontent.com/youran717/skybot/main/linux/install.sh | sh
```

需要系统已有 Python 3（没有的话脚本会提示用 apt / dnf / pacman 装，
不会替你 sudo）。程序装到 `~/skybot`，`skybot` 命令放 `~/.local/bin`
（不在 PATH 里时脚本会提醒补一句 export）。

### 已经下载了 tar.gz 包

```bash
tar -xzf skybot-linux-0.6.6.tar.gz
cd skybot-linux-0.6.6
./install.sh
```

不想装到 `~/skybot` 就改环境变量：`SKYBOT_HOME=/opt/skybot ./install.sh`
（注意要有写权限）。

## 启动 / 停止

```bash
skybot              # 启动，终端打印横幅和控制台地址
skybot --no-browser # 同上（默认就不开浏览器，这个参数留着兼容）
skybot --port 7493  # 指定控制台端口（默认 7493）
./start.sh          # 在安装目录里也可以这样启动
```

停止：在运行 SkyBOT 的终端按 **Ctrl+C**。

手机上用 Termux 跑时，浏览器打开 `http://127.0.0.1:7493` 就能进控制台。
想让局域网里别的设备也能进，在控制台「系统设置」里开局域网访问并设
管理员密码，然后用手机的局域网 IP 加 7493 端口访问。
Termux 切后台可能被安卓杀掉，重要时在 Termux 里先运行
`termux-wake-lock`（需装 Termux:API）防休眠杀进程。

## 数据目录

数据目录就是**与程序同目录的 `skybot-data/`**（默认 `~/skybot/skybot-data`）：
配置、密钥、日志、插件、知识库、pip 装的库、更新包（`updates/`）全在里面，
只存本机。更新覆盖程序文件时不会动它，备份就是把这个文件夹拷走。
想换位置：`skybot --data-dir /别的/路径`，或设环境变量 `SKYBOT_DATA_DIR`。

## 应用内更新

控制台「系统设置 → 更新」点「检查更新」：有新版本且发布页里有 Linux 包
（`skybot-linux-*.tar.gz`）时，会出现「应用内下载更新」按钮。点它后端
直接把包下载到 `skybot-data/updates/`，界面显示进度条、已下载大小和
速度（MB / MB/s），不跳外部浏览器；发布页给了 sha256 校验值时会自动
校验，对不上会删掉并报错。下载完界面会给出解压覆盖命令，大致是：

```bash
tar -xzf ~/skybot/skybot-data/updates/skybot-linux-<新版本>.tar.gz -C ~/skybot --strip-components=1
```

解压覆盖后重启 SkyBOT（Ctrl+C 停掉再运行 `skybot`）即可，
`skybot-data` 里的数据不受影响。

## 开机自启（可选，不依赖 systemd 也能跑）

- **普通 Linux**：包里带了可选的 `skybot.service`（systemd 用户服务）。
  ```bash
  mkdir -p ~/.config/systemd/user
  cp ~/skybot/skybot.service ~/.config/systemd/user/
  systemctl --user daemon-reload
  systemctl --user enable --now skybot
  ```
  或者在控制台「系统设置」里打开「开机自动启动」，程序会自动写这个
  用户服务并 enable。服务器上想注销后还跑，再执行
  `loginctl enable-linger $USER`。
- **Termux**：没有 systemd。装 Termux:Boot 后把启动脚本放
  `~/.termux/boot/skybot.sh`，内容一行 `~/skybot/skybot --no-browser &`，
  并 `chmod +x ~/.termux/boot/skybot.sh`，开机打开 Termux:Boot 就会拉起。

## 插件市场（SkyBOT / AstrBot 双切换）

控制台「插件 → 插件市场」顶部可切换两个市场，并可按名称/作者/简介搜索：

- **SkyBOT 市场**：GitHub 上带 `skybot-plugin` topic 的仓库。
- **AstrBot 市场**：AstrBot 官方插件市场索引，默认官方源
  `https://cloud.astrbot.app/api/v1/market/plugins.json`，打不开时自动回退
  官方插件集合仓库（`AstrBotDevs/AstrBot_Plugins_Collection` 的
  `plugin_cache_original.json`）和 jsDelivr 镜像。列表显示名称、作者、
  简介、版本和星标；点「安装」走现有的 AstrBot 插件导入逻辑（优先下市场
  给的 zip，没有就下仓库源码，依赖自动 pip 装）。
  官方索引打不开时，可在「系统设置 → AstrBot 市场索引 URL」换成镜像或
  自己的索引 JSON 地址（留空用官方源）。

## 内存 / 存储显示

总览页和「系统设置 → 运行环境」显示内存、存储、数据目录、日志大小，
统一用 **GB、一位小数**；MB 只用在下载速度和包大小上。

## 常见问题

- **7493 端口被占**：程序会自动顺延到下一个空位，终端横幅里打印的
  地址就是实际地址；也可以 `skybot --port 别的端口`。
- **pip 装不了插件依赖**：Termux 先 `pkg install python-pip`；
  Debian/Ubuntu 先 `sudo apt install python3-pip`。带编译的库在
  Termux 上很多没有轮子装不上，优先纯 Python 库。
- **启动时自动打开控制台**：默认关，只打印地址。设置里打开后，
  Termux 用 `termux-open-url`（需 Termux:API），桌面 Linux 用默认浏览器。
- **打开数据文件夹没反应**：无头服务器/Termux 没有图形文件管理器，
  界面会直接显示数据目录路径，终端里 `cd ~/skybot/skybot-data` 即可。

## 源码结构（仓库 linux/ 目录）

- `app/`：主程序（main.py / api.py / platforms.py / pluginapi.py /
  astrbot_compat.py / astrbot_io.py / qrcodegen.py / ui.html），纯标准库。
- `ui_template.html` + `preview.css` + `ui.js`：控制台界面源码，
  `build.py` 拼成 `app/ui.html` 并打包 tar.gz。
- `install.sh` / `skybot` / `start.sh` / `skybot.service`：安装与启动。
- `examples/`：AstrBot 示例插件。
- `test_astrbot_io.py` / `test_plugin_compat.py` / `test_linux.py`：本地测试。
