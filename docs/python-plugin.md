# SkyBOT Python 插件开发

SkyBOT 的外部插件用 Python 写，解释器已内置在 App 里（官方 CPython 3.14，
arm64），不用另外装环境，不用编译。插件跑在独立进程里，报错只记日志、
执行超过 10 秒会被重启，不会把 App 弄崩。

> 插件等于在本机运行代码，权限只是声明与提示，不是安全沙箱。
> 只安装你信任来源的插件。

## 插件包格式

一个 zip，包内根目录放两个文件（可以再带其他 .py 模块和数据文件）：

```
skybot-plugin-hello-1.0.0.zip
├── plugin.json   插件清单
└── main.py       入口代码（entry 可改名）
```

命名规范（想进插件市场必须遵守，自用不强制）：

- GitHub 仓库名 `skybot-plugin-xxxx`（全小写连字符，如 `skybot-plugin-weather`），
  并给仓库加 Topic：`skybot-plugin`，市场靠这个检测。
- 插件包文件名 `skybot-plugin-xxxx-版本号.zip`。
- `plugin.json` 的 `id` 写 `xxxx`（小写字母数字连字符），`name` 写中文显示名。

### plugin.json

```json
{
  "id": "hello",
  "name": "你好示例",
  "version": "1.0.0",
  "author": "你的名字",
  "description": "一句话说明这个插件干什么",
  "entry": "main.py",
  "apiVersion": 1,
  "permissions": ["message.receive", "message.reply", "log", "config"],
  "repo": "https://github.com/你/skybot-plugin-hello"
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 插件唯一 id，小写字母数字连字符 |
| `name` | 是 | 中文显示名 |
| `version` | 是 | 版本号，如 `1.0.0` |
| `author` | 否 | 作者 |
| `description` | 否 | 说明 |
| `entry` | 否 | 入口文件，默认 `main.py` |
| `apiVersion` | 否 | 插件 API 版本，当前为 1 |
| `permissions` | 否 | 见下表，没声明的能力会被忽略 |
| `repo` | 否 | 仓库链接 |

权限：`message.receive` 收消息、`message.reply` 回复、`log` 写日志、
`config` 读写自身配置、`ai` 调用 AI、`network` 访问网络、`file` 访问文件。

## 写插件（AstrBot 风格）

```python
from skybot import Star, command, keyword, on_message


class Main(Star):
    @command("hello")
    async def hello(self, event):
        # 用户发 /hello 或 hello 时触发
        self.context.log("hello 被触发")
        yield event.plain_result("你好，我是 Python 插件！")

    @keyword("天气")
    def weather(self, event):
        # 消息包含「天气」时触发，同步函数直接 return 文本
        return "今天晴（示例）"

    @on_message
    def all_messages(self, event):
        # 每条消息都调用，返回 None 表示不处理
        return None
```

也可以用最简单的模块级写法：

```python
def on_message(event, ctx):
    if event.text == "在吗":
        return "在的"
    return None
```

### event（消息事件）

| 属性 | 说明 |
|---|---|
| `event.text` / `event.message_str` | 消息文本 |
| `event.platform` | `qq` / `wechat` / `qqofficial` / `discord` |
| `event.chat_type` | `private` 私聊 / `group` 群聊 |
| `event.sender_id` | 发送者 id（QQ 号或微信用户 id） |
| `event.group_id` | 群号（私聊为 0） |
| `event.bot_id` / `event.bot_name` | 哪个机器人收到的（多机器人隔离） |
| `event.is_group()` / `event.is_private()` | 是否群聊/私聊 |
| `event.plain_result(文本)` | 生成一条回复（配合 yield） |
| `event.stop_event()` | 阻止后续插件和 AI 处理这条消息 |

处理器可以是普通函数（return 文本）、async 函数、async 生成器（yield 多条）。
返回 `None` 表示不处理，消息继续走其他插件和 AI。
消息处理顺序：内置指令 → Python 插件（按安装顺序，第一个回复的胜出）→ AI。

### self.context / ctx（插件上下文）

| 方法 | 说明 |
|---|---|
| `ctx.log(文本)` | 写日志到 App 日志页（需 `log` 权限） |
| `ctx.config(key, 默认值)` | 读自身配置（需 `config` 权限，按插件隔离持久化） |
| `ctx.set_config(key, value)` | 写自身配置 |
| `ctx.ai(prompt)` | 调当前配置文件里的对话模型，返回回复文本（需 `ai` 权限） |
| `ctx.reply(文本)` | 回复当前消息（可多次调用） |
| `ctx.plugin_id` | 插件自身 id |

## 标准库与第三方库

内置完整标准库（json、urllib、asyncio、sqlite3、ssl 等都能用，
去掉了 test/idle/tkinter 等用不上的部分）。

0.1.3 起内置 pip：插件页「pip 库」可装纯 Python 第三方库
（如 requests、beautifulsoup4），可选清华/PyPI 官方/阿里云/自定义镜像源，
装好的库所有插件共用，`import` 即可。带编译的库如 numpy、Pillow
在安卓上没有兼容包，装不了。纯 Python 单文件库也可以把 .py 放进插件包。

插件可在 plugin.json 声明依赖，安装插件后自动 pip 安装：

```json
"dependencies": ["requests", "beautifulsoup4>=4.12"]
```

## 安装与发布

- 本地安装：插件页右下角加号按钮，选 zip 文件导入。
- GitHub 安装：插件页填仓库链接，App 下载最新 Release 里的
  `skybot-plugin-*.zip`。
- 上市场：仓库按命名规范起名 + 加 Topic `skybot-plugin`，
  发布 Release 并上传插件包 zip，即可被 SkyBOT 市场收录。
- 示例插件：`examples/hello-python/`，App 插件页也可一键安装。

## AstrBot 插件兼容（0.2.4 起）

0.5.1 起插件市场支持双切换：SkyBOT 市场（GitHub topic `skybot-plugin`）
与 AstrBot 官方市场，切换状态会被记住。AstrBot 插件除从官方市场安装外，
也可由用户填写链接导入：插件页「导入 AstrBot 插件」填 GitHub
仓库链接（没有 Release 安装包会自动下源码包）或 zip 直链，也可以点右下角
加号导入本地 zip。包内要有 `metadata.yaml` + `main.py`（可带
`_conf_schema.json`、`pages/<页>/index.html`、`requirements.txt`）。

兼容层提供常用 API：`astrbot.api.star` 的 `Star/Context/register`、
`astrbot.api.event` 的 `filter.command/command_group/regex/event_message_type`、
`AstrMessageEvent`（`plain_result/chain_result/get_sender_id` 等）、
`astrbot.api.message_components` 常用组件、`astrbot.api.logger`。
指令参数按注解转换（`name: str`、`n: int`、`GreedyStr`）。深度 API
（LLM 工具、平台内部对象等）仅提供空实现，不保证全部兼容。示例见
`examples/astrbot-hello/`。

插件带 `pages/<页>/index.html` 时，已安装列表显示「打开面板」，在 App 内
WebView 打开；没带不显示。面板页面可用注入的 bridge 读写配置：

```js
const cfg = window.skybot.getConfig();      // 或 SkyBOTBridge.getConfig() 返回 JSON 字符串
window.skybot.setConfig({greeting: "哈喽"}); // 保存并重载插件
```

插件带 `_conf_schema.json` 时显示「插件配置」，App 按 schema 原生渲染表单
（string/text/int/float/bool/options/list/object），保存后传给插件
`config`（AstrBot 插件 `__init__(context, config)` 收到，`config.save_config()`
可回写）。
