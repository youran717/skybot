# SkyBOT Windows 免安装版源码

交付：GitHub Release 附件 `skybot-windows-0.2.3-test.exe`（单文件约 24MB，GUI 子系统，带图标，免安装）

## 结构
- `launcher/launcher.c`：C 启动器，zig cc 交叉编译 x86_64-windows-gnu。
  exe 尾部附加 stored zip payload（runtime/ = Python 3.12.8 embeddable，
  app/ = 应用代码）。首次运行解压到 exe 同目录 `skybot-data`，版本标记
  `skybot-data/.version` 一致则跳过解压；更新 exe 只覆盖 runtime/app，
  不动 config/插件/知识库。拉起 `runtime\pythonw.exe app\main.py`。
- `app/main.py`：核心（配置/AI 管线/插件/知识库/任务/pip/统计）+ 控制台服务，
  Edge `--app` 窗口打开，没有 Edge 用默认浏览器。端口默认 6185，被占自动顺延；
  已在运行时双击只打开已有控制台。
- `app/platforms.py`：六平台（微信 ClawBot iLink 扫码、QQ 个人号 OneBot v11
  反向监听+正向连接、QQ 官方网关、Discord Gateway、Telegram 长轮询、
  Matrix /sync），协议照安卓版源码移植，纯标准库含自写 WebSocket。
- `app/api.py`：本机 HTTP 接口；局域网模式要管理员密码；密钥接口脱敏、日志脱敏。
- `app/pluginapi.py`：插件 API（Star/command/keyword/on_message），与安卓版文档一致。
- `ui_template.html` + `preview.css`（取自桌面预览）+ `ui.js` → 构建时拼成 `app/ui.html`，
  左菜单右内容十页。
- `vendor/`：python-3.12.8-embed-amd64.zip、pip wheel（运行时首次 pip 时解到
  skybot-data/pipboot）、nayuki qrcodegen.py（MIT，微信二维码 SVG）。
- `build.py`：拼 UI、组 payload、zig 编译、附加 payload；同时产 Linux 版
  启动器 `launcher/skybot-test-linux` 测解压逻辑。

## 重新打包
```bash
cd windows && python3 build.py  # 需自备 zig、vendor/python-3.12.8-embed-amd64.zip 与 pip wheel（大二进制不进仓库）
```

## 已知未做
- 语音回复开关只是配置项，未接 TTS/ASR；识图未做，生图走 media 提供商
  `/images/generations`（/画图 指令）。
- 无系统托盘（浏览器 app 窗口形态）；关窗口不退出，退出在系统设置危险区。
- 插件同进程加载（安卓版独立进程），超时 10 秒跳过但线程无法强杀。
- 尚未在真实 Windows 电脑上完整验证：embeddable Python 的 ._pth 路径、Edge app 窗口、
  开机自启注册表、中文路径都只做了代码层处理。
