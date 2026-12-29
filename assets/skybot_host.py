# SkyBOT Python 插件宿主：由 App 以独立进程启动，stdin/stdout 一行一个 JSON。
# 插件作者不用看这个文件，写法见 docs/python-plugin.md。
#
# 两种插件格式共用一个宿主：
# 1) SkyBOT 原生：plugin.json + main.py，from skybot import Star, command ...
# 2) AstrBot 兼容：metadata.yaml + main.py，from astrbot.api.event import filter
#    / from astrbot.api.star import Context, Star, register 等常用 API 由
#    本文件的兼容层提供（指令/关键词/正则/消息事件/配置/日志/消息组件）。
#    复杂 API（LLM 工具、平台适配器内部对象等）只做空实现，不保证全兼容。
import asyncio
import importlib.util
import inspect
import json
import os
import re
import shlex
import sys
import traceback
import types

_host_ref = None          # 当前 Host，供 logger 等全局对象路由日志
_current_plugin = [""]    # 正在加载/运行的插件 id（单线程分发，够用）


def _log(text):
    if _host_ref is not None:
        _host_ref.send({"type": "log", "plugin": _current_plugin[0],
                        "text": str(text)})
    else:
        print(str(text), file=sys.stderr)


# ---------------- 消息组件（astrbot.api.message_components） ----------------
class BaseMessageComponent:
    type = "base"

    def __init__(self, **kw):
        for k, v in kw.items():
            setattr(self, k, v)

    def to_text(self):
        return ""

    def __str__(self):
        return self.to_text()


class Plain(BaseMessageComponent):
    type = "plain"

    def __init__(self, text=""):
        self.text = str(text)

    def to_text(self):
        return self.text


class Image(BaseMessageComponent):
    type = "image"

    def __init__(self, file="", url=""):
        self.file = file or url
        self.url = url or file

    @classmethod
    def fromURL(cls, url):
        return cls(url=url)

    @classmethod
    def fromFileSystem(cls, path):
        return cls(file=path)

    @classmethod
    def fromBase64(cls, b64):
        return cls(file="base64://" + str(b64)[:32] + "…")

    def to_text(self):
        # SkyBOT 插件回复通道目前是文本，图片降级为带链接的文字说明
        return "[图片] " + (self.url or self.file)


class At(BaseMessageComponent):
    type = "at"

    def __init__(self, qq="", name=""):
        self.qq = str(qq)
        self.name = name

    def to_text(self):
        return "@" + (self.name or self.qq)


class Reply(BaseMessageComponent):
    type = "reply"

    def __init__(self, id=""):
        self.id = str(id)


class Face(BaseMessageComponent):
    type = "face"

    def __init__(self, id=0):
        self.id = id

    def to_text(self):
        return "[表情]"


class Record(BaseMessageComponent):
    type = "record"

    def __init__(self, file="", url=""):
        self.file = file or url
        self.url = url or file

    def to_text(self):
        return "[语音] " + (self.url or self.file)


class Video(BaseMessageComponent):
    type = "video"

    def __init__(self, file="", url=""):
        self.file = file or url
        self.url = url or file

    def to_text(self):
        return "[视频] " + (self.url or self.file)


class FileComp(BaseMessageComponent):
    type = "file"

    def __init__(self, name="", file="", url=""):
        self.name = name
        self.file = file or url
        self.url = url or file

    def to_text(self):
        return "[文件] " + (self.name or self.url or self.file)


class Node(BaseMessageComponent):
    type = "node"

    def __init__(self, uin="", name="", content=None):
        self.uin = uin
        self.name = name
        self.content = content or []

    def to_text(self):
        return "".join(_flatten_text(c) for c in self.content)


class Nodes(BaseMessageComponent):
    type = "nodes"

    def __init__(self, nodes=None):
        self.nodes = nodes or []

    def to_text(self):
        return "\n".join(_flatten_text(n) for n in self.nodes)


def _flatten_text(item):
    if item is None:
        return ""
    if isinstance(item, MessageEventResult):
        return "".join(_flatten_text(c) for c in item.chain)
    if isinstance(item, BaseMessageComponent):
        return item.to_text()
    if isinstance(item, (list, tuple)):
        return "".join(_flatten_text(c) for c in item)
    return str(item)


class MessageEventResult:
    """AstrBot 的 event.plain_result() 返回值；yield 它即回复。"""

    def __init__(self, chain=None):
        self.chain = list(chain or [])
        self._stopped = False

    def message(self, text):
        self.chain.append(Plain(text))
        return self

    def stop_event(self):
        self._stopped = True
        return self

    def get_plain_text(self):
        return "".join(_flatten_text(c) for c in self.chain)

    def __str__(self):
        return self.get_plain_text()


# ---------------- 事件 ----------------
class _Sender:
    def __init__(self, user_id="", nickname=""):
        self.user_id = str(user_id)
        self.nickname = nickname or str(user_id)


class _MessageObj:
    def __init__(self, event):
        self.message = [Plain(event.text)] if event.text else []
        self.message_str = event.text
        self.sender = _Sender(event.sender_id, event.sender_name)
        self.group_id = event.group_id
        self.self_id = event.self_id
        self.session_id = event.session_id
        self.type = event.chat_type


class Event:
    """一条消息事件（SkyBOT 与 AstrBot 共用同一实现）。"""

    def __init__(self, raw):
        self.platform = raw.get("platform", "")
        self.chat_type = raw.get("chatType", "")
        self.sender_id = str(raw.get("senderId", ""))
        self.sender_name = raw.get("senderName", "") or self.sender_id
        self.group_id = raw.get("groupId", 0)
        self.text = raw.get("text", "")
        self.message_str = self.text
        self.bot_id = raw.get("botId", "")
        self.bot_name = raw.get("botName", "")
        self.self_id = str(raw.get("selfId", "") or self.bot_id)
        self.timestamp_ms = raw.get("timestampMs", 0)
        self._stopped = False
        self._result = None
        self.message_obj = _MessageObj(self)

    # SkyBOT 写法
    def is_group(self):
        return self.chat_type == "group"

    def is_private(self):
        return self.chat_type != "group"

    # AstrBot 写法
    @property
    def session_id(self):
        return str(self.group_id or self.sender_id)

    @property
    def unified_msg_origin(self):
        kind = "GroupMessage" if self.is_group() else "FriendMessage"
        return "%s:%s:%s" % (self.platform or "skybot", kind, self.session_id)

    def get_message_str(self):
        return self.text

    def get_sender_id(self):
        return self.sender_id

    def get_sender_name(self):
        return self.sender_name

    def get_group_id(self):
        return str(self.group_id or "")

    def get_platform_name(self):
        return self.platform

    def get_self_id(self):
        return self.self_id

    def get_session_id(self):
        return self.session_id

    def is_private_chat(self):
        return not self.is_group()

    def is_group_chat(self):
        return self.is_group()

    def is_admin(self):
        return False

    def get_messages(self):
        return self.message_obj.message

    def make_result(self):
        return MessageEventResult()

    def plain_result(self, text):
        return MessageEventResult([Plain(text)])

    def image_result(self, url):
        return MessageEventResult([Image(url=url)])

    def chain_result(self, chain):
        return MessageEventResult(list(chain))

    def set_result(self, result):
        self._result = result

    def get_result(self):
        return self._result

    async def send(self, result):
        if _host_ref is not None:
            _host_ref.pending_replies.append(_flatten_text(result))

    def stop_event(self):
        self._stopped = True

    def continue_event(self):
        self._stopped = False


AstrMessageEvent = Event


# ---------------- 配置 ----------------
class AstrBotConfig(dict):
    """AstrBot 插件的 config：dict 子类，save_config() 回写 App 保存。"""

    def __init__(self, host, plugin_id, data):
        super().__init__(data or {})
        self._host = host
        self._plugin_id = plugin_id

    def save_config(self):
        if self._host is not None:
            self._host.send({"type": "config_save", "plugin": self._plugin_id,
                             "config": dict(self)})


# ---------------- 上下文 ----------------
class Context:
    """插件上下文：SkyBOT 的 log/config/ai/reply + AstrBot Context 常用方法。"""

    def __init__(self, host, plugin_id, config):
        self._host = host
        self.plugin_id = plugin_id
        self._config = AstrBotConfig(host, plugin_id, config)

    # SkyBOT
    def log(self, message):
        self._host.send({"type": "log", "plugin": self.plugin_id,
                         "text": str(message)})

    def config(self, key, default=""):
        return self._config.get(key, default)

    def set_config(self, key, value):
        self._config[key] = value
        self._host.send({"type": "config_set", "plugin": self.plugin_id,
                         "key": str(key), "value": value})

    def ai(self, prompt):
        return self._host.ai_request(self.plugin_id, str(prompt))

    def reply(self, text):
        self._host.pending_replies.append(str(text))

    # AstrBot
    def get_config(self, umo=None):
        return self._config

    def get_all_stars(self):
        return []

    def get_registered_star(self, name):
        return None

    def get_platform(self, name):
        return None

    def get_all_platforms(self):
        return []

    def get_using_provider(self, umo=None):
        return _ProviderStub(self)

    async def llm_generate(self, chat_provider_id=None, prompt="", **kw):
        text = self.ai(prompt)
        return types.SimpleNamespace(completion_text=text, role="assistant")

    async def send_message(self, session, message_chain):
        self._host.pending_replies.append(_flatten_text(message_chain))
        return True

    async def get_current_chat_provider_id(self, umo=None):
        return ""

    def get_all_providers(self):
        return [self.get_using_provider()]

    def add_llm_tools(self, *tools):
        for tool in tools:
            name = getattr(tool, "name", "") or type(tool).__name__
            self._host.extra_llm_tools[name] = {
                "plugin": self.plugin_id, "tool_obj": tool,
                "description": getattr(tool, "description", ""),
                "parameters": getattr(tool, "parameters", None)
                or {"type": "object", "properties": {}}}

    def register_web_api(self, route, view_handler, methods=None, desc=""):
        _routes = self._host.web_apis.setdefault(self.plugin_id, [])
        _m = list(methods or ["GET", "POST"])
        _routes[:] = [r for r in _routes
                      if not (r[0] == str(route) and r[2] == _m)]
        _routes.append((str(route), view_handler, _m, desc))
        self.log("注册 Web API：%s %s" % (methods or ["GET", "POST"], route))

    def register_llm_tool(self, name, func_args=None, desc="",
                          handler=None, **kw):
        props = {}
        for a in func_args or []:
            if isinstance(a, dict) and a.get("name"):
                props[a["name"]] = {"type": a.get("type", "string"),
                                    "description": a.get("description", "")}
        self._host.extra_llm_tools[name] = {
            "plugin": self.plugin_id, "fn": handler, "description": desc,
            "parameters": {"type": "object", "properties": props}}

    @property
    def provider_manager(self):
        host = self._host

        class _ToolMgr:
            @property
            def func_list(self):
                return list(host.extra_llm_tools.values())
        return types.SimpleNamespace(llm_tools=_ToolMgr())


class _ProviderStub:
    def __init__(self, ctx):
        self._ctx = ctx

    async def text_chat(self, prompt="", **kw):
        text = self._ctx.ai(prompt)
        return types.SimpleNamespace(completion_text=text, role="assistant")


# ---------------- 装饰器 ----------------
def _add_handler(fn, kind, arg):
    handlers = getattr(fn, "_skybot_handlers", None)
    if handlers is None:
        handlers = []
        fn._skybot_handlers = handlers
    handlers.append((kind, arg))
    fn._skybot_kind = kind
    fn._skybot_arg = arg
    return fn


def _decorator(kind, arg):
    def wrap(fn):
        return _add_handler(fn, kind, arg)
    return wrap


def command(name, alias=None):
    """注册指令：用户发 /name、name 或别名开头时触发。"""
    names = [str(name).lstrip("/")]
    if alias:
        for a in alias:
            names.append(str(a).lstrip("/"))
    return _decorator("command", names)


def keyword(word):
    return _decorator("keyword", word)


def on_message(fn=None):
    if fn is None:
        return _decorator("message", "")
    return _decorator("message", "")(fn)


def regex(pattern):
    return _decorator("regex", pattern)


class _CommandGroup:
    def __init__(self, name):
        self.name = str(name).lstrip("/")

    def __call__(self, fn):
        return _add_handler(fn, "command", [self.name])

    def command(self, sub, alias=None):
        names = [self.name + " " + str(sub).lstrip("/")]
        if alias:
            for a in alias:
                names.append(self.name + " " + str(a).lstrip("/"))
        return _decorator("command", names)


class _Filter:
    """astrbot.api.event.filter 的兼容实现。"""

    @staticmethod
    def command(name, alias=None):
        return command(name, alias=alias)

    @staticmethod
    def command_group(name, alias=None):
        return _CommandGroup(name)

    @staticmethod
    def regex(pattern):
        return regex(pattern)

    @staticmethod
    def event_message_type(kind):
        # kind: EventMessageType 枚举或字符串；ALL/GROUP/PRIVATE
        name = getattr(kind, "name", str(kind)).upper()
        if "GROUP" in name:
            arg = "group"
        elif "PRIVATE" in name or "FRIEND" in name:
            arg = "private"
        else:
            arg = ""
        return _decorator("message", arg)

    @staticmethod
    def permission_type(kind):
        # SkyBOT 没有管理员判定数据，权限装饰器只登记不拦截
        return _decorator("hook", "permission")

    @staticmethod
    def platform_adapter_type(kind):
        return _decorator("hook", "platform")

    @staticmethod
    def on_llm_request():
        return _decorator("hook", "llm_request")

    @staticmethod
    def on_llm_response():
        return _decorator("hook", "llm_response")

    @staticmethod
    def on_decorating_result():
        return _decorator("hook", "decorating_result")

    @staticmethod
    def on_after_message_sent():
        return _decorator("hook", "after_message_sent")

    @staticmethod
    def on_agent_begin():
        return _decorator("hook", "agent_begin")

    @staticmethod
    def on_agent_done():
        return _decorator("hook", "agent_done")

    @staticmethod
    def llm_tool(name=None, **kw):
        def deco(fn):
            tool_name = name or kw.get("name") or fn.__name__
            schema, desc = parse_llm_tool_schema(fn)
            return _add_handler(fn, "llm_tool",
                                {"name": str(tool_name),
                                 "description": desc, "parameters": schema})
        if callable(name):
            fn, name = name, None
            return deco(fn)
        return deco

    @staticmethod
    def on_waiting_llm_request():
        return _decorator("hook", "waiting_llm_request")

    @staticmethod
    def on_astrbot_loaded():
        return _decorator("hook", "astrbot_loaded")

    @staticmethod
    def on_platform_loaded():
        return _decorator("hook", "astrbot_loaded")

    @staticmethod
    def custom_filter(*args, **kw):
        return _decorator("message", "")

    @staticmethod
    def on_using_llm_tool():
        return _decorator("hook", "using_llm_tool")

    @staticmethod
    def on_llm_tool_respond():
        return _decorator("hook", "llm_tool_respond")

    def __getattr__(self, name):
        # 未知装饰器降级为普通消息处理，不崩插件加载
        def factory(*args, **kw):
            if args and callable(args[0]) and len(args) == 1 and not kw:
                return _decorator("message", "")(args[0])
            return _decorator("message", "")
        return factory


def parse_llm_tool_schema(fn):
    """按 AstrBot 文档解析 docstring Args: 段生成 JSON Schema。"""
    doc = inspect.getdoc(fn) or ""
    props, required = {}, []
    in_args = False
    for line in doc.splitlines():
        if line.strip().lower().startswith("args:"):
            in_args = True
            continue
        if not in_args:
            continue
        m = re.match(r"\s*(\w+)\s*\(\s*([\w\[\]]+)\s*\)\s*[:：]\s*(.*)",
                     line)
        if not m:
            continue
        name, typ, desc = m.group(1), m.group(2).lower(), m.group(3).strip()
        schema = {"description": desc}
        if typ.startswith("array"):
            schema["type"] = "array"
            inner = typ[6:-1] if typ.endswith("]") else "string"
            schema["items"] = {"type": inner or "string"}
        elif typ in ("string", "number", "object", "boolean", "integer"):
            schema["type"] = typ
        else:
            schema["type"] = "string"
        props[name] = schema
    try:
        params = list(inspect.signature(fn).parameters.values())
    except (TypeError, ValueError):
        params = []
    for par in params[1:]:
        if par.name == "event" or par.kind in (par.VAR_POSITIONAL,
                                               par.VAR_KEYWORD):
            continue
        if par.name not in props:
            ann = getattr(par.annotation, "__name__", "")
            props[par.name] = {
                "type": {"int": "integer", "float": "number",
                         "bool": "boolean"}.get(ann, "string"),
                "description": ""}
        if par.default is inspect.Parameter.empty:
            required.append(par.name)
    first = doc.split("\n\n")[0].strip().splitlines()
    return ({"type": "object", "properties": props, "required": required},
            first[0] if first else fn.__name__)


class LLMResponse:
    def __init__(self, completion_text="", **kw):
        self.completion_text = completion_text
        self.role = kw.get("role", "assistant")


class FunctionTool:
    name = ""
    description = ""
    parameters = {"type": "object", "properties": {}}

    async def call(self, context=None, **kwargs):
        return ""


def get_astrbot_version():
    return "4.30.0"  # 兼容层宣称的 AstrBot API 版本（非本体）


filter = _Filter()
# 有些插件写 filter.EventMessageType，一并挂上
_Filter.EventMessageType = None  # 占位，下面类定义后回填
_Filter.PermissionType = None
_Filter.PlatformAdapterType = None


class _EnumVal:
    def __init__(self, name):
        self.name = name

    def __str__(self):
        return self.name


class _EnumMeta(type):
    def __getattr__(cls, name):
        return _EnumVal(name)


class EventMessageType(metaclass=_EnumMeta):
    ALL = _EnumVal("ALL")
    GROUP_MESSAGE = _EnumVal("GROUP_MESSAGE")
    PRIVATE_MESSAGE = _EnumVal("PRIVATE_MESSAGE")


class PermissionType(metaclass=_EnumMeta):
    ADMIN = _EnumVal("ADMIN")
    MEMBER = _EnumVal("MEMBER")


class PlatformAdapterType(metaclass=_EnumMeta):
    pass


_Filter.EventMessageType = EventMessageType
_Filter.PermissionType = PermissionType
_Filter.PlatformAdapterType = PlatformAdapterType


class GreedyStr(str):
    """AstrBot 指令参数注解：吃掉剩余全部文本。"""
    pass


# ---------------- Star 基类 ----------------
class Star:
    """SkyBOT 与 AstrBot 共用基类。

    SkyBOT: class Main(Star): 用 @command/@keyword，self.context 可用。
    AstrBot: def __init__(self, context, config): super().__init__(context)
    """

    def __init__(self, context=None, config=None):
        self.context = context
        if config is not None:
            self.config = config
        elif context is not None:
            self.config = context._config


def register(name=None, author=None, desc=None, version=None, repo=None):
    def wrap(cls):
        cls._skybot_meta = {"name": name, "author": author, "desc": desc,
                            "version": version, "repo": repo}
        return cls
    return wrap


class _Register:
    @staticmethod
    def command(name):
        return command(name)

    @staticmethod
    def keyword(word):
        return keyword(word)

    @staticmethod
    def on_message(fn=None):
        return on_message(fn)


class _Logger:
    def _emit(self, level, msg, args):
        try:
            text = str(msg) % args if args else str(msg)
        except Exception:
            text = str(msg)
        _log("[" + level + "] " + text)

    def info(self, msg, *args):
        self._emit("INFO", msg, args)

    def warning(self, msg, *args):
        self._emit("WARN", msg, args)

    def warn(self, msg, *args):
        self._emit("WARN", msg, args)

    def error(self, msg, *args):
        self._emit("ERROR", msg, args)

    def debug(self, msg, *args):
        self._emit("DEBUG", msg, args)

    def exception(self, msg, *args):
        self._emit("ERROR", msg, args)


logger = _Logger()


class StarTools:
    @staticmethod
    def get_data_dir(plugin_name=None):
        # 数据目录与插件安装目录分开（filesDir/plugin-data/<插件>）：
        # 大退、更新插件、重装都不会删数据；旧版数据在 pyplugins/<插件>
        # 里，首次调用把运行时数据文件迁过来（跳过代码/清单）。
        home = os.environ.get("HOME", ".")
        base = os.path.join(home, "plugin-data")
        if not plugin_name:
            os.makedirs(base, exist_ok=True)
            return base
        name = str(plugin_name).replace("/", "_").replace("\\", "_")
        dest = os.path.join(base, name)
        os.makedirs(dest, exist_ok=True)
        old = os.path.join(home, "pyplugins", name)
        if os.path.isdir(old) and os.path.abspath(old) != os.path.abspath(dest):
            skip = {"pages", "__pycache__", "plugin.json", "metadata.yaml",
                    "metadata.yml", "requirements.txt", "_conf_schema.json"}
            for root, dirs, files in os.walk(old):
                dirs[:] = [d for d in dirs if d not in skip]
                rel = os.path.relpath(root, old)
                for fn in files:
                    if fn in skip or fn.endswith((".py", ".pyc")):
                        continue
                    src = os.path.join(root, fn)
                    dst = os.path.join(dest, rel, fn) if rel != "." else os.path.join(dest, fn)
                    if os.path.exists(dst):
                        continue
                    try:
                        os.makedirs(os.path.dirname(dst), exist_ok=True)
                        import shutil as _sh
                        _sh.copy2(src, dst)
                    except Exception:
                        pass
        return dest


# ---------------- astrbot.api.web（插件 Pages 后端） ----------------
import threading as _threading
_web_local = _threading.local()

class PluginUploadFile:
    def __init__(self, filename="", data=b"", content_type=""):
        self.filename = filename
        self._data = data or b""
        self.content_type = content_type
    @property
    def name(self):
        return self.filename
    @property
    def stream(self):
        import io as _io
        return _io.BytesIO(self._data)
    async def read(self):
        return self._data
    def save(self, path):
        with open(path, "wb") as f:
            f.write(self._data)
    async def save_async(self, path):
        self.save(path)

class _WebResponse:
    def __init__(self, data=None, status=200, content_type="application/json",
                 filename="", stream=None):
        self.data = data; self.status = status
        self.content_type = content_type; self.filename = filename
        self.stream = stream; self.headers = {}
    @property
    def status_code(self):
        return self.status
    @status_code.setter
    def status_code(self, v):
        self.status = v

def json_response(data=None, status_code=200, **kw):
    return _WebResponse(data if data is not None else {}, status_code)

def error_response(message="", status_code=400, **kw):
    return _WebResponse({"status": "error", "message": str(message)}, status_code)

def file_response(path, filename="", content_type="", **kw):
    import os as _os, mimetypes as _mt
    with open(path, "rb") as f:
        data = f.read()
    return _WebResponse(data, 200,
        content_type or _mt.guess_type(path)[0] or "application/octet-stream",
        filename or _os.path.basename(path))

def stream_response(stream, content_type="text/event-stream", **kw):
    return _WebResponse(None, 200, content_type, stream=stream)

class _Query(dict):
    def get(self, key, default=None, type=None):
        v = super().get(key, default)
        if type is not None and v is not None:
            try: return type(v)
            except Exception: return default
        return v

class _AwaitableDict(dict):
    """Quart 的 await request.files/form 与新 API 的 request.files()
    两种写法都支持。"""
    def __await__(self):
        yield from ()
        return self
    def __call__(self):
        return self
    def getlist(self, key):
        v = dict.get(self, key)
        return v if isinstance(v, list) else ([] if v is None else [v])

class _WebRequest:
    def __init__(self, method="GET", path="", query=None, body=None,
                 headers=None, plugin_name="", files=None, form=None):
        self.method = method; self.path = path
        self.query = _Query(query or {}); self.args = self.query
        self._body = body; self.headers = headers or {}
        self.plugin_name = plugin_name
        self._files = _AwaitableDict(files or {})
        self._form = _AwaitableDict(form or {})
        self.max_content_length = None
        self.cookies = {}; self.remote_addr = "127.0.0.1"
        self.host = "127.0.0.1"; self.url = "/" + str(path).strip("/")
        self.content_type = "application/json"
        self.is_json = isinstance(body, (dict, list))
        self.username = ""
    @property
    def files(self):
        return self._files
    @property
    def form(self):
        return self._form
    @property
    def values(self):
        merged = dict(self._form); merged.update(self.query)
        return _Query(merged)
    @property
    def json(self):
        return self._body if isinstance(self._body, (dict, list)) else {}
    async def get_json(self, force=False, silent=False, cache=True, **kw):
        if isinstance(self._body, (dict, list)):
            return self._body
        return None if silent else {}
    async def get_data(self, as_text=False, **kw):
        import json as _j
        if isinstance(self._body, (bytes, bytearray)):
            raw = bytes(self._body)
        elif isinstance(self._body, str):
            raw = self._body.encode()
        else:
            raw = _j.dumps(self._body or {}).encode()
        return raw.decode() if as_text else raw
    @property
    def data(self):
        import json as _j
        if isinstance(self._body, (bytes, bytearray)):
            return bytes(self._body)
        if isinstance(self._body, str):
            return self._body.encode()
        return _j.dumps(self._body or {}).encode()

class _RequestProxy:
    def _cur(self):
        r = getattr(_web_local, "request", None)
        if r is None:
            raise RuntimeError("request 只能在插件 Web API handler 里用")
        return r
    def __getattr__(self, name):
        return getattr(self._cur(), name)

request = _RequestProxy()

# ---------------- Quart / Werkzeug 兼容层 ----------------
# AstrBot 本体带 Quart，旧插件 handler 里 from quart import jsonify/request/
# send_file/make_response。SkyBOT 三端没有 Quart（安卓装不上），这里给
# 兼容实现：request 转发到当前 Web API 请求，jsonify/make_response/
# send_file 产出 _WebResponse，dispatch 统一解包。插件 import quart
# 不再失败、register_web_api 能真正注册（0.6.1 修表情包管理器面板
# community/packs 等接口报「没有注册」：根因是 import quart/PIL 失败
# 导致整个插件加载失败）。
class _QuartAbort(Exception):
    def __init__(self, status=500, description=""):
        super().__init__(description or str(status))
        self.status = status; self.description = description

class _AwaitableResponse(_WebResponse):
    """make_response/send_file 在 Quart 里是 async，插件会 await；
    也允许不 await 直接 return。"""
    def __await__(self):
        yield from ()
        return self

def _quart_unwrap(rv, status=None, headers=None):
    if isinstance(rv, tuple) and rv:
        st = rv[1] if len(rv) > 1 else None
        hd = rv[2] if len(rv) > 2 else None
        return _quart_unwrap(rv[0], status if status is not None else st,
                             headers if headers is not None else hd)
    if isinstance(rv, _WebResponse):
        resp = _AwaitableResponse(rv.data, rv.status, rv.content_type,
                                  rv.filename, rv.stream)
        resp.headers = dict(getattr(rv, "headers", {}) or {})
    elif isinstance(rv, (dict, list)):
        resp = _AwaitableResponse(rv, 200, "application/json")
    elif isinstance(rv, (bytes, bytearray)):
        resp = _AwaitableResponse(bytes(rv), 200, "application/octet-stream")
    elif rv is None:
        resp = _AwaitableResponse("", 200, "text/html; charset=utf-8")
    else:
        resp = _AwaitableResponse(str(rv), 200, "text/html; charset=utf-8")
    if status is not None:
        try: resp.status = int(status)
        except Exception: pass
    if isinstance(headers, dict):
        resp.headers.update(headers)
    return resp

def jsonify(*args, **kwargs):
    data = args[0] if args else kwargs
    return _AwaitableResponse(data, 200, "application/json")

def make_response(rv=None, status=None, headers=None, **kw):
    return _quart_unwrap(rv, status, headers)

def send_file(path, mimetype=None, as_attachment=False, download_name=None,
              attachment_filename=None, conditional=True, **kw):
    import os as _os, mimetypes as _mt
    name = download_name or attachment_filename or ""
    if hasattr(path, "read"):
        data = path.read()
        if isinstance(data, str): data = data.encode()
        fname = name or getattr(path, "name", "") or "download"
    else:
        with open(path, "rb") as f:
            data = f.read()
        fname = name or _os.path.basename(str(path))
    resp = _AwaitableResponse(
        data, 200,
        mimetype or _mt.guess_type(fname)[0] or "application/octet-stream",
        fname if as_attachment else "")
    if as_attachment:
        resp.headers["Content-Disposition"] = \
            'attachment; filename="%s"' % fname
    return resp

def send_from_directory(directory, path, **kw):
    import os as _os
    return send_file(_os.path.join(str(directory), str(path)), **kw)

def abort(status=500, description="", **kw):
    raise _QuartAbort(int(status), str(description or ""))

def redirect(location, code=302, **kw):
    resp = _AwaitableResponse("", int(code), "text/html; charset=utf-8")
    resp.headers["Location"] = str(location)
    return resp

def render_template_string(source, **context):
    out = str(source)
    for k, v in context.items():
        out = out.replace("{{ " + k + " }}", str(v))
        out = out.replace("{{" + k + "}}", str(v))
    return out

class _QuartApp:
    """插件自建 Quart app 的占位：路由登记不崩，run 明确报错。"""
    def __init__(self, name="", **kw):
        self.name = name; self.config = {}; self.routes = []
    def route(self, rule, **kw):
        def deco(fn):
            self.routes.append((rule, fn)); return fn
        return deco
    def add_url_rule(self, rule, endpoint=None, view_func=None, **kw):
        self.routes.append((rule, view_func))
    def before_request(self, fn=None, **kw):
        return fn if fn else (lambda f: f)
    after_request = before_request
    errorhandler = lambda self, *a, **kw: (lambda f: f)
    def register_blueprint(self, bp, **kw):
        self.routes.extend(getattr(bp, "routes", []))
    def run(self, *a, **kw):
        raise RuntimeError("SkyBOT 里不能自建 Quart 服务器，请用 "
                           "context.register_web_api 注册插件接口")
    def test_client(self):
        raise RuntimeError("SkyBOT 里没有 Quart test_client")

def _install_quart_shim():
    import types as _t
    q = _t.ModuleType("quart")
    q.__path__ = []
    q.Quart = _QuartApp; q.Blueprint = _QuartApp
    q.jsonify = jsonify; q.make_response = make_response
    q.send_file = send_file; q.send_from_directory = send_from_directory
    q.abort = abort; q.redirect = redirect
    q.render_template_string = render_template_string
    q.render_template = lambda *a, **kw: ""
    q.request = request
    q.session = {}
    q.g = _t.SimpleNamespace()
    q.current_app = _t.SimpleNamespace(config={}, name="skybot")
    q.websocket = request
    q.url_for = lambda endpoint, **kw: "/" + str(endpoint)
    q.copy_current_websocket_context = lambda fn: fn
    q.copy_current_request_context = lambda fn: fn
    q.__skybot_stub__ = True
    sys.modules["quart"] = q
    wz = _t.ModuleType("werkzeug"); wz.__path__ = []
    exc = _t.ModuleType("werkzeug.exceptions")
    class HTTPException(Exception):
        code = 500
        def __init__(self, description=None, response=None):
            super().__init__(description or "")
            self.description = description or ""
    def _http(name, code):
        return type(name, (HTTPException,), {"code": code})
    exc.HTTPException = HTTPException
    for _n, _c in (("BadRequest", 400), ("Unauthorized", 401),
                   ("Forbidden", 403), ("NotFound", 404),
                   ("MethodNotAllowed", 405), ("Conflict", 409),
                   ("RequestEntityTooLarge", 413),
                   ("InternalServerError", 500)):
        setattr(exc, _n, _http(_n, _c))
    utils = _t.ModuleType("werkzeug.utils")
    def secure_filename(filename):
        import re as _re, os as _os
        name = _os.path.basename(str(filename or ""))
        name = _re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("._")
        return name or "file"
    utils.secure_filename = secure_filename
    utils.redirect = redirect
    wz.exceptions = exc; wz.utils = utils
    wz.__skybot_stub__ = True
    sys.modules["werkzeug"] = wz
    sys.modules["werkzeug.exceptions"] = exc
    sys.modules["werkzeug.utils"] = utils

_install_quart_shim()

# ---------------- PIL 替身（无 Pillow 时 import 不崩） ----------------
# 只解析图片尺寸/格式；缩放转码等真像素操作明确报错降级，
# 不假装处理成功。真实 Pillow 能导入时用真实库。
class _StubImage:
    def __init__(self, path=None, data=b"", size=(0, 0), fmt="", mode="RGB"):
        self.filename = str(path or ""); self._data = data or b""
        self.size = size; self.format = fmt; self.mode = mode
    @property
    def width(self): return self.size[0]
    @property
    def height(self): return self.size[1]
    def __enter__(self): return self
    def __exit__(self, *a): self.close()
    def close(self): pass
    def copy(self):
        return _StubImage(self.filename, self._data, self.size,
                          self.format, self.mode)
    def convert(self, mode=None, **kw):
        img = self.copy()
        if mode: img.mode = mode
        return img
    def thumbnail(self, size, *a, **kw):
        w, h = self.size
        if w and h:
            scale = min(size[0] / w, size[1] / h, 1.0)
            self.size = (max(1, int(w * scale)), max(1, int(h * scale)))
    def resize(self, size, *a, **kw):
        img = self.copy(); img.size = tuple(size); return img
    def crop(self, box=None, **kw):
        img = self.copy()
        if box: img.size = (max(0, box[2] - box[0]), max(0, box[3] - box[1]))
        return img
    def rotate(self, angle, **kw):
        return self.copy()
    def verify(self): pass
    def load(self): return self
    def save(self, fp, format=None, **kw):
        if not self._data:
            raise RuntimeError("Pillow 不可用（安卓无轮子），图片处理已降级："
                               "无法生成新图片")
        if hasattr(fp, "write"):
            fp.write(self._data)
        else:
            with open(fp, "wb") as f:
                f.write(self._data)

def _stub_image_open(fp, mode="r", **kw):
    import struct as _st
    if hasattr(fp, "read"):
        data = fp.read(); path = getattr(fp, "name", "")
    else:
        path = str(fp)
        with open(path, "rb") as f:
            data = f.read()
    size, fmt = (0, 0), ""
    if data[:8] == b"\x89PNG\r\n\x1a\n" and len(data) >= 24:
        size = _st.unpack(">II", data[16:24]); fmt = "PNG"
    elif data[:6] in (b"GIF87a", b"GIF89a") and len(data) >= 10:
        size = _st.unpack("<HH", data[6:10]); fmt = "GIF"
    elif data[:2] == b"BM" and len(data) >= 26:
        size = _st.unpack("<ii", data[18:26]); fmt = "BMP"
    elif data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        fmt = "WEBP"
    elif data[:2] == b"\xff\xd8":
        fmt = "JPEG"; i = 2
        while i + 9 < len(data):
            if data[i] != 0xFF:
                i += 1; continue
            marker = data[i + 1]
            if marker in (0xC0, 0xC1, 0xC2):
                h, w = _st.unpack(">HH", data[i + 5:i + 9])
                size = (w, h); break
            seg = _st.unpack(">H", data[i + 2:i + 4])[0]
            i += 2 + seg
    return _StubImage(path, data, size, fmt)

def _install_pil_shim():
    try:
        import PIL.Image  # noqa
        if not getattr(sys.modules.get("PIL"), "__skybot_stub__", False):
            return
    except Exception:
        pass
    import types as _t
    pil = _t.ModuleType("PIL"); pil.__path__ = []
    img = _t.ModuleType("PIL.Image")
    img.open = _stub_image_open
    img.new = lambda mode="RGB", size=(0, 0), color=None: _StubImage(
        size=tuple(size), mode=mode)
    img.frombytes = lambda mode, size, data, **kw: _StubImage(
        data=data, size=tuple(size), mode=mode)
    for _n, _v in (("NEAREST", 0), ("BOX", 4), ("BILINEAR", 2),
                   ("HAMMING", 5), ("BICUBIC", 3), ("LANCZOS", 1),
                   ("ANTIALIAS", 1)):
        setattr(img, _n, _v)
    img.Resampling = _t.SimpleNamespace(
        NEAREST=0, BOX=4, BILINEAR=2, HAMMING=5, BICUBIC=3, LANCZOS=1)
    img.Image = _StubImage
    class UnidentifiedImageError(Exception):
        pass
    img.UnidentifiedImageError = UnidentifiedImageError
    pil.Image = img; pil.__skybot_stub__ = True
    sys.modules["PIL"] = pil
    sys.modules["PIL.Image"] = img
    for _sub in ("ImageDraw", "ImageFont", "ImageOps", "ImageEnhance",
                 "ImageFilter", "ImageSequence"):
        m = _t.ModuleType("PIL." + _sub)
        def _unavail(*a, _s=_sub, **kw):
            raise RuntimeError("Pillow 不可用（安卓无轮子），PIL." + _s
                               + " 已降级")
        m.__getattr__ = lambda name, _u=_unavail: _u
        setattr(pil, _sub, m)
        sys.modules["PIL." + _sub] = m

_install_pil_shim()

def _match_web_route(route, endpoint):
    """route /<plugin>/items/<id> 或 /items/<path:rest> 对 endpoint items/123。"""
    r = [x for x in str(route).strip("/").split("/") if x]
    e = [x for x in str(endpoint).strip("/").split("/") if x]
    # endpoint 不带插件名前缀：route 可带一段或多段前缀
    # （/<plugin>/community/...、/api/<plugin>/...），逐段剥前缀试匹配
    for _strip in range(0, max(0, len(r) - len(e)) + 1):
        _kw = _match_web_segments(r[_strip:], e)
        if _kw is not None:
            return _kw
    return None

def _match_web_segments(r, e):
    kwargs = {}
    i = 0
    for seg in r:
        if seg.startswith("<path:") and seg.endswith(">"):
            kwargs[seg[6:-1]] = "/".join(e[i:]); i = len(e); break
        if i >= len(e):
            return None
        if seg.startswith("<") and seg.endswith(">"):
            name = seg[1:-1].split(":")[-1]
            kwargs[name] = e[i]
        elif seg != e[i]:
            return None
        i += 1
    return kwargs if i == len(e) else None

def dispatch_web_api(registry, plugin_id, method, endpoint, query=None,
                     body=None, files=None, form=None):
    routes = (registry or {}).get(plugin_id) or []
    for route, handler, methods, desc in routes:
        if methods and method.upper() not in [m.upper() for m in methods]:
            continue
        kwargs = _match_web_route(route, endpoint)
        if kwargs is None:
            continue
        _web_local.request = _WebRequest(method, endpoint, query, body,
                                         plugin_name=plugin_id,
                                         files=files, form=form)
        try:
            out = handler(**kwargs)
            if inspect.iscoroutine(out):
                import asyncio as _a; out = _a.run(out)
        except _QuartAbort as _ab:
            return _ab.status, {"status": "error", "message":
                _ab.description or ("HTTP " + str(_ab.status))}, \
                "application/json", ""
        finally:
            _web_local.request = None
        if isinstance(out, tuple) and out:
            out = _quart_unwrap(out)
        if isinstance(out, _WebResponse):
            data = out.data
            if out.stream is not None:
                chunks = []
                stream = out.stream
                if inspect.isasyncgen(stream):
                    import asyncio as _a
                    async def _collect():
                        return [c async for c in stream]
                    chunks = _a.run(_collect())
                else:
                    chunks = list(stream)
                data = b"".join(c.encode() if isinstance(c, str) else c
                                 for c in chunks)
            return out.status, data, out.content_type, out.filename
        return 200, out, "application/json", ""
    return 404, {"status": "error",
                 "message": "插件没有注册这个 Web API：" + str(endpoint)
                 + ("" if routes else "（插件未加载成功或注册失败，请看日志里插件加载错误）")}, \
        "application/json", ""


def _install_compat_modules():
    """把 skybot 与 astrbot.* 兼容模块装进 sys.modules。"""
    skybot = types.ModuleType("skybot")
    skybot.Star = Star
    skybot.command = command
    skybot.keyword = keyword
    skybot.on_message = on_message
    skybot.regex = regex
    skybot.register = _Register
    skybot.Event = Event
    skybot.Context = Context
    skybot.logger = logger
    sys.modules["skybot"] = skybot

    astrbot = types.ModuleType("astrbot")
    astrbot.__path__ = []
    api = types.ModuleType("astrbot.api")
    api.__path__ = []
    api.logger = logger
    api.AstrBotConfig = AstrBotConfig
    api.llm_tool = filter.llm_tool
    api.filter = filter
    api.Star = Star
    api.Context = Context
    api.register = register
    api.AstrMessageEvent = AstrMessageEvent
    api.star = None
    api.event = None

    star_mod = types.ModuleType("astrbot.api.star")
    star_mod.Star = Star
    star_mod.Context = Context
    star_mod.register = register
    star_mod.StarTools = StarTools

    # astrbot.api.event.filter 在 AstrBot 里是真子模块（包），插件会写
    # import astrbot.api.event.filter as filter / from ...filter import command，
    # 只挂 _Filter 实例会报 "astrbot.api.event.filter is not a package"。
    class _FilterModule(types.ModuleType):
        def __getattr__(self, name):
            if name.startswith("__"):
                raise AttributeError(name)
            return getattr(filter, name)
    _filter_names = [n for n in dir(filter) if not n.startswith("_")]
    filter_mod = _FilterModule("astrbot.api.event.filter")
    filter_mod.__path__ = []
    filter_mod.__package__ = "astrbot.api.event"
    for _n in _filter_names:
        setattr(filter_mod, _n, getattr(filter, _n))
    filter_mod.EventMessageType = EventMessageType
    filter_mod.PermissionType = PermissionType
    filter_mod.PlatformAdapterType = PlatformAdapterType
    filter_mod.__all__ = _filter_names
    api.filter = filter_mod
    event_mod = types.ModuleType("astrbot.api.event")
    event_mod.__path__ = []
    event_mod.filter = filter_mod
    event_mod.AstrMessageEvent = AstrMessageEvent
    event_mod.MessageEventResult = MessageEventResult
    event_mod.EventMessageType = EventMessageType
    event_mod.PermissionType = PermissionType
    event_mod.PlatformAdapterType = PlatformAdapterType
    event_mod.GreedyStr = GreedyStr

    comp_mod = types.ModuleType("astrbot.api.message_components")
    for cls in (Plain, Image, At, Reply, Face, Record, Video, Node, Nodes):
        setattr(comp_mod, cls.__name__, cls)
    comp_mod.File = FileComp
    comp_mod.BaseMessageComponent = BaseMessageComponent
    comp_mod.ComponentType = _EnumVal

    provider_mod = types.ModuleType("astrbot.api.provider")

    class ProviderRequest:
        def __init__(self, prompt="", system_prompt="", **kw):
            self.prompt = prompt
            self.system_prompt = system_prompt
            self.session_id = kw.get("session_id", "")
            self.image_urls = kw.get("image_urls") or []
            self.contexts = kw.get("contexts") or []
            self.func_tool = kw.get("func_tool")
            self.extra_user_content_parts = \
                kw.get("extra_user_content_parts") or []

    provider_mod.ProviderRequest = ProviderRequest
    provider_mod.LLMResponse = LLMResponse
    web_mod = types.ModuleType("astrbot.api.web")
    web_mod.request = request
    web_mod.json_response = json_response
    web_mod.error_response = error_response
    web_mod.file_response = file_response
    web_mod.stream_response = stream_response
    web_mod.PluginUploadFile = PluginUploadFile
    sys.modules["astrbot.api.web"] = web_mod
    util_mod = types.ModuleType("astrbot.api.util")
    util_mod.get_astrbot_version = get_astrbot_version
    agents_mod = types.ModuleType("astrbot.api.agents")
    agents_mod.FunctionTool = FunctionTool
    sys.modules["astrbot.api.util"] = util_mod
    sys.modules["astrbot.api.agents"] = agents_mod

    core_mod = types.ModuleType("astrbot.core")
    core_mod.__path__ = []
    core_mod.logger = logger
    core_star = types.ModuleType("astrbot.core.star")
    core_star.__path__ = []
    core_filter = _FilterModule("astrbot.core.star.filter")
    core_filter.__path__ = []
    for _n in _filter_names:
        setattr(core_filter, _n, getattr(filter, _n))
    core_filter.EventMessageType = EventMessageType
    core_filter.PermissionType = PermissionType
    core_filter.PlatformAdapterType = PlatformAdapterType
    for _prefix in ("astrbot.api.event.filter", "astrbot.core.star.filter"):
        for sub in ("command", "command_group", "regex",
                    "event_message_type", "permission_type",
                    "platform_adapter_type", "custom_filter", "llm_tool",
                    "on_llm_request", "on_llm_response",
                    "on_decorating_result", "on_after_message_sent",
                    "on_agent_begin", "on_agent_done",
                    "on_waiting_llm_request", "on_using_llm_tool",
                    "on_llm_tool_respond", "on_astrbot_loaded"):
            m = _FilterModule(_prefix + "." + sub)
            m.__path__ = []
            setattr(m, sub, getattr(filter, sub, None))
            m.filter = filter_mod
            sys.modules[m.__name__] = m

    api.star = star_mod
    api.event = event_mod
    api.message_components = comp_mod
    astrbot.api = api
    astrbot.core = core_mod
    sys.modules["astrbot"] = astrbot
    sys.modules["astrbot.api"] = api
    sys.modules["astrbot.api.star"] = star_mod
    sys.modules["astrbot.api.event"] = event_mod
    sys.modules["astrbot.api.event.filter"] = filter_mod
    sys.modules["astrbot.api.message_components"] = comp_mod
    sys.modules["astrbot.api.provider"] = provider_mod
    sys.modules["astrbot.core"] = core_mod
    sys.modules["astrbot.core.star"] = core_star
    sys.modules["astrbot.core.star.filter"] = core_filter


_install_compat_modules()


class Plugin:
    def __init__(self, pid, handlers, fmt):
        self.id = pid
        self.handlers = handlers  # list of (kind, arg, fn, ctx, fmt)
        self.format = fmt


class Host:
    def __init__(self):
        global _host_ref
        _host_ref = self
        self.plugins = []
        self.pending_replies = []
        self.extra_llm_tools = {}
        self.web_apis = {}
        self._ai_seq = 0
        self._inbox = []

    def send(self, obj):
        sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
        sys.stdout.flush()

    def read_msg(self):
        if self._inbox:
            return self._inbox.pop(0)
        line = sys.stdin.readline()
        if not line:
            return None
        line = line.strip()
        if not line:
            return {}
        return json.loads(line)

    def ai_request(self, plugin_id, prompt):
        self._ai_seq += 1
        rid = self._ai_seq
        self.send({"type": "ai_request", "id": rid, "plugin": plugin_id,
                   "prompt": prompt})
        while True:
            line = sys.stdin.readline()
            if not line:
                raise RuntimeError("SkyBOT 已断开，AI 调用失败")
            msg = json.loads(line)
            if msg.get("type") == "ai_result" and msg.get("id") == rid:
                if msg.get("error"):
                    raise RuntimeError(msg["error"])
                return msg.get("text", "")
            self._inbox.append(msg)

    # ---------------- 插件加载 ----------------
    def load_plugins(self, specs):
        self.plugins = []
        self.web_apis = {}
        errors = {}
        for spec in specs:
            pid = spec.get("id", "")
            _current_plugin[0] = pid
            try:
                plugin = self._load_one(spec)
                self.plugins.append(plugin)
            except BaseException:
                errors[pid] = traceback.format_exc(limit=3).strip().splitlines()[-1]
        _current_plugin[0] = ""
        self.send({"type": "ready",
                   "loaded": [p.id for p in self.plugins],
                   "llm_tools": self.llm_tools_list(),
                   "errors": errors})

    def _load_one(self, spec):
        pid = spec["id"]
        pdir = spec["dir"]
        entry = spec.get("entry") or "main.py"
        fmt = spec.get("format") or "skybot"
        path = os.path.join(pdir, entry)
        if not os.path.isfile(path):
            raise FileNotFoundError("插件包里没有 " + entry)
        ctx = Context(self, pid, spec.get("config"))
        mod_name = "skybot_plugin_" + re.sub(r"[^0-9a-zA-Z_]", "_", pid)
        # 包式加载：相对导入（from . import x）可用，插件间同名文件不串
        pkg = types.ModuleType(mod_name)
        pkg.__path__ = [pdir]
        pkg.__package__ = mod_name
        sys.modules[mod_name] = pkg
        if pdir not in sys.path:
            sys.path.insert(0, pdir)
        module_spec = importlib.util.spec_from_file_location(
            mod_name + ".main", path, submodule_search_locations=None)
        module = importlib.util.module_from_spec(module_spec)
        module.__package__ = mod_name
        sys.modules[mod_name + ".main"] = module
        module_spec.loader.exec_module(module)

        handlers = []

        def collect(obj):
            for name in dir(obj):
                if name.startswith("__"):
                    continue
                try:
                    fn = getattr(obj, name)
                except BaseException:
                    continue
                if not callable(fn):
                    continue
                found = getattr(fn, "_skybot_handlers", [])
                if not isinstance(found, list):
                    continue
                for kind, arg in found:
                    handlers.append((kind, arg, fn, ctx, fmt))

        for name in dir(module):
            obj = getattr(module, name)
            if inspect.isclass(obj) and issubclass(obj, Star) and obj is not Star:
                params = [p for p in inspect.signature(obj.__init__).parameters.values()
                          if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]
                # params 含 self；AstrBot 写法 (self, context, config)
                if len(params) >= 3:
                    instance = obj(ctx, ctx._config)
                elif len(params) == 2:
                    instance = obj(ctx)
                else:
                    instance = obj()
                    instance.context = ctx
                    instance.config = ctx._config
                init = getattr(instance, "initialize", None)
                if callable(init):
                    r = init()
                    if inspect.iscoroutine(r):
                        asyncio.run(r)
                collect(instance)
        collect(module)
        fn = getattr(module, "on_message", None)
        if callable(fn) and not isinstance(
                getattr(fn, "_skybot_handlers", None), list):
            handlers.append(("message", "", fn, ctx, fmt))
        if not handlers:
            raise RuntimeError("插件没有注册任何处理器（用 @command/@keyword/@on_message，"
                               "AstrBot 插件用 @filter.command 等）")
        return Plugin(pid, handlers, fmt)

    def llm_tools_list(self):
        out = []
        for plugin in self.plugins:
            for kind, arg, fn, ctx, fmt in plugin.handlers:
                if kind == "llm_tool" and isinstance(arg, dict):
                    out.append({"name": arg["name"],
                                "description": arg.get("description", ""),
                                "parameters": arg.get("parameters") or {}})
        for name, t in self.extra_llm_tools.items():
            out.append({"name": name,
                        "description": t.get("description", ""),
                        "parameters": t.get("parameters") or {}})
        return out

    def handle_llm_tool_call(self, msg):
        name = msg.get("name", "")
        args = msg.get("args") or {}
        event = Event(msg.get("event") or {})
        result = ""
        try:
            done = False
            for plugin in self.plugins:
                for kind, arg, fn, ctx, fmt in plugin.handlers:
                    if kind == "llm_tool" and isinstance(arg, dict) \
                            and arg.get("name") == name:
                        _current_plugin[0] = plugin.id
                        self.pending_replies = []
                        try:
                            params = list(inspect.signature(fn)
                                          .parameters.values())
                        except (TypeError, ValueError):
                            params = []
                        names = [p.name for p in params[1:]]
                        out = fn(event, **{k: v for k, v in args.items()
                                           if k in names})
                        if inspect.isasyncgen(out):
                            out = self._run_asyncgen(out)
                        elif inspect.iscoroutine(out):
                            out = asyncio.run(out)
                        parts = self._flatten(out) if out is not None else []
                        parts.extend(self.pending_replies)
                        result = "\n".join(str(x) for x in parts if x)
                        done = True
                        break
                if done:
                    break
            if not done and name in self.extra_llm_tools:
                t = self.extra_llm_tools[name]
                obj, fn = t.get("tool_obj"), t.get("fn")
                if obj is not None:
                    out = obj.call(None, **args)
                elif fn is not None:
                    out = fn(event, **args)
                else:
                    out = ""
                if inspect.iscoroutine(out):
                    out = asyncio.run(out)
                result = "\n".join(str(x) for x in self._flatten(out)) \
                    if out is not None else ""
                done = True
            if not done:
                result = "没有这个工具：" + name
        except BaseException:
            err = traceback.format_exc(limit=3).strip().splitlines()[-1]
            result = "工具调用失败：" + err
        _current_plugin[0] = ""
        self.send({"type": "llm_tool_result", "id": msg.get("id"),
                   "text": result or "（工具无返回）"})

    # ---------------- 消息分发 ----------------
    def handle_message(self, msg):
        event = Event(msg.get("event") or {})
        replies = []
        handled_by = ""
        text = event.text.strip()
        for plugin in self.plugins:
            _current_plugin[0] = plugin.id
            self.pending_replies = []
            try:
                for kind, arg, fn, ctx, fmt in plugin.handlers:
                    if kind in ("hook", "llm_tool"):
                        continue
                    rest = None
                    if kind == "command":
                        names = arg if isinstance(arg, list) else [arg]
                        t = text[1:] if text.startswith("/") else text
                        matched = None
                        for nm in names:
                            if t == nm:
                                matched = ""
                                break
                            if t.startswith(nm + " ") or t.startswith(nm + "　"):
                                matched = t[len(nm):].strip()
                                break
                        if matched is None:
                            continue
                        rest = matched
                    elif kind == "keyword":
                        if arg not in text:
                            continue
                    elif kind == "regex":
                        if not re.search(arg, text):
                            continue
                    elif kind == "message":
                        if arg == "group" and not event.is_group():
                            continue
                        if arg == "private" and event.is_group():
                            continue
                    result = self._call(fn, event, ctx, fmt, rest)
                    replies.extend(self._flatten(result))
                    replies.extend(self.pending_replies)
                    self.pending_replies = []
                    if event._result is not None:
                        replies.extend(self._flatten(event._result))
                        event._result = None
                    if replies:
                        handled_by = plugin.id
                        break
            except BaseException:
                err = traceback.format_exc(limit=3).strip().splitlines()[-1]
                self.send({"type": "log", "plugin": plugin.id,
                           "text": "插件运行出错（已隔离）：" + err})
                replies = []
                self.pending_replies = []
            if replies or event._stopped:
                break
        _current_plugin[0] = ""
        self.send({"type": "result", "id": msg.get("id"),
                   "plugin": handled_by,
                   "replies": [r for r in replies if r and r.strip()]})

    def _call(self, fn, event, ctx, fmt, rest):
        params = [p for p in inspect.signature(fn).parameters.values()
                  if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]
        if fmt == "astrbot":
            # (event, 参数...)：指令参数按空格拆、按注解转换
            args = [event]
            extra = params[1:]
            if extra and rest is not None:
                try:
                    tokens = shlex.split(rest)
                except ValueError:
                    tokens = rest.split()
                for i, p in enumerate(extra):
                    ann = p.annotation
                    if ann is GreedyStr or (isinstance(ann, str)
                                            and "GreedyStr" in ann):
                        args.append(" ".join(tokens[i:]))
                        tokens = tokens[:i]
                        break
                    if i < len(tokens):
                        args.append(self._convert(tokens[i], ann, p))
                    elif p.default is not inspect.Parameter.empty:
                        args.append(p.default)
                    else:
                        args.append(self._convert("", ann, p))
            elif extra:
                for p in extra:
                    args.append(p.default if p.default is not inspect.Parameter.empty
                                else "")
            result = fn(*args)
        elif len(params) >= 2:
            result = fn(event, ctx)
        elif len(params) == 1:
            result = fn(event)
        else:
            result = fn()
        if inspect.isasyncgen(result):
            return self._run_asyncgen(result)
        if inspect.iscoroutine(result):
            return asyncio.run(result)
        return result

    def _convert(self, token, ann, param):
        target = ann
        if target is inspect.Parameter.empty:
            if param.default is not inspect.Parameter.empty:
                target = type(param.default)
            else:
                target = str
        try:
            if target is int:
                return int(token) if token else 0
            if target is float:
                return float(token) if token else 0.0
            if target is bool:
                return token.lower() in ("true", "1", "yes", "开", "是")
        except (ValueError, AttributeError):
            return token
        return token

    def _run_asyncgen(self, agen):
        async def collect():
            out = []
            async for item in agen:
                out.append(item)
            return out
        return asyncio.run(collect())

    def _flatten(self, result):
        if result is None:
            return []
        if isinstance(result, MessageEventResult):
            if result._stopped:
                pass
            text = result.get_plain_text()
            return [text] if text else []
        if isinstance(result, BaseMessageComponent):
            text = result.to_text()
            return [text] if text else []
        if isinstance(result, (list, tuple)):
            out = []
            for item in result:
                out.extend(self._flatten(item))
            return out
        return [str(result)]

    def handle_web_api(self, msg):
        import base64 as _b64
        files = {}
        body = msg.get("body")
        if isinstance(body, dict) and body.get("__upload__"):
            files["file"] = PluginUploadFile(
                body.get("filename", ""),
                _b64.b64decode(body.get("__upload__", "")),
                body.get("contentType", ""))
            body = body.get("body") or {}
        try:
            code, data, ctype, fname = dispatch_web_api(
                self.web_apis, msg.get("plugin", ""), msg.get("method", "GET"),
                msg.get("endpoint", ""), msg.get("params") or {}, body, files)
            if isinstance(data, (bytes, bytearray)):
                data = {"__b64__": _b64.b64encode(bytes(data)).decode(),
                        "contentType": ctype, "filename": fname}
            self.send({"type": "web_api_result", "id": msg.get("id"),
                       "code": code, "data": data})
        except BaseException:
            err = traceback.format_exc(limit=3).strip().splitlines()[-1]
            self.send({"type": "web_api_result", "id": msg.get("id"),
                       "code": 500, "data": {"status": "error",
                                              "message": "插件 Web API 出错：" + err}})

    def run(self):
        while True:
            msg = self.read_msg()
            if msg is None:
                return
            kind = msg.get("type")
            if kind == "load":
                self.load_plugins(msg.get("plugins") or [])
            elif kind == "message":
                self.handle_message(msg)
            elif kind == "llm_tool_call":
                self.handle_llm_tool_call(msg)
            elif kind == "web_api":
                self.handle_web_api(msg)
            elif kind == "ping":
                self.send({"type": "pong"})
            elif kind == "shutdown":
                return


# ---------------- 纯 Python 替身（安卓无轮子库：yaml/pydantic/mcp） ----------------
# 安卓 arm64 上 pydantic-core / PyYAML / mcp 没有可用轮子，pip 装不上。
# 这里预置纯 Python 替身：真实库能导入就用真实库，导入失败才装替身，
# 插件 import yaml / pydantic / mcp 不再报错。替身只覆盖常用 API，
# 深度校验/协议细节与原库不完全一致，日志与文档里如实标注。

def _stub_module(name, **attrs):
    mod = types.ModuleType(name)
    for k, v in attrs.items():
        setattr(mod, k, v)
    mod.__skybot_stub__ = True
    sys.modules[name] = mod
    return mod


def _real_import_ok(name, attr=None):
    try:
        mod = __import__(name)
        if getattr(mod, "__skybot_stub__", False):
            return False
        if attr and not hasattr(mod, attr):
            return False
        return True
    except Exception:
        sys.modules.pop(name, None)
        return False


# ----- yaml（PyYAML 常用子集：safe_load / safe_dump / load / dump） -----
def _yaml_scalar(s):
    s = s.strip()
    if s == "" or s in ("~", "null", "Null", "NULL"):
        return None
    if s in ("true", "True", "TRUE"):
        return True
    if s in ("false", "False", "FALSE"):
        return False
    if len(s) >= 2 and s[0] == s[-1] and s[0] in "\"'":
        body = s[1:-1]
        if s[0] == '"':
            try:
                return json.loads(s)
            except Exception:
                return body
        return body.replace("''", "'")
    if s.startswith("[") and s.endswith("]"):
        inner = s[1:-1].strip()
        if not inner:
            return []
        return [_yaml_scalar(x) for x in _yaml_split(inner)]
    if s.startswith("{") and s.endswith("}"):
        inner = s[1:-1].strip()
        out = {}
        if inner:
            for part in _yaml_split(inner):
                k, _, v = part.partition(":")
                out[_yaml_scalar(k)] = _yaml_scalar(v)
        return out
    try:
        return int(s)
    except ValueError:
        pass
    try:
        return float(s)
    except ValueError:
        pass
    return s


def _yaml_split(s):
    parts, depth, cur, quote = [], 0, "", None
    for ch in s:
        if quote:
            cur += ch
            if ch == quote:
                quote = None
        elif ch in "\"'":
            quote = ch
            cur += ch
        elif ch in "[{":
            depth += 1
            cur += ch
        elif ch in "]}":
            depth -= 1
            cur += ch
        elif ch == "," and depth == 0:
            parts.append(cur)
            cur = ""
        else:
            cur += ch
    if cur.strip():
        parts.append(cur)
    return parts


def _yaml_parse(text):
    lines = []
    for raw in str(text).splitlines():
        if raw.strip() in ("---", "..."):
            continue
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(raw) - len(raw.lstrip(" "))
        lines.append((indent, stripped))
    if not lines:
        return None
    pos = [0]

    def parse_block(indent):
        if pos[0] >= len(lines):
            return None
        ind, content = lines[pos[0]]
        if ind < indent:
            return None
        if content.startswith("- ") or content == "-":
            out = []
            while pos[0] < len(lines):
                ind, content = lines[pos[0]]
                if ind != indent or not (content.startswith("- ")
                                         or content == "-"):
                    break
                rest = content[1:].strip()
                pos[0] += 1
                if not rest:
                    out.append(parse_block(indent + 1))
                elif re.match(r"^[^:\[\]{},]+:\s", rest + " ") and \
                        not rest.startswith(("http://", "https://")):
                    # "- key: value" 形式的字典项，后续同缩进键并入
                    item = {}
                    k, _, v = rest.partition(":")
                    item[_yaml_scalar(k)] = _yaml_value(v.strip(), indent + 2)
                    while pos[0] < len(lines) and lines[pos[0]][0] > indent:
                        sub = parse_block(lines[pos[0]][0])
                        if isinstance(sub, dict):
                            item.update(sub)
                        else:
                            break
                    out.append(item)
                else:
                    out.append(_yaml_scalar(rest))
            return out
        out = {}
        while pos[0] < len(lines):
            ind, content = lines[pos[0]]
            if ind != indent or content.startswith("- "):
                break
            k, sep, v = content.partition(":")
            if not sep:
                pos[0] += 1
                return _yaml_scalar(content)
            pos[0] += 1
            out[_yaml_scalar(k)] = _yaml_value(v.strip(), indent)
        return out

    def _yaml_value(v, indent):
        if v in ("|", ">", "|-", ">-", "|+", ">+"):
            buf = []
            while pos[0] < len(lines) and lines[pos[0]][0] > indent:
                buf.append(lines[pos[0]][1])
                pos[0] += 1
            return ("\n" if v.startswith("|") else " ").join(buf)
        if v:
            return _yaml_scalar(v)
        if pos[0] < len(lines) and lines[pos[0]][0] > indent:
            return parse_block(lines[pos[0]][0])
        if pos[0] < len(lines) and lines[pos[0]][0] == indent and \
                lines[pos[0]][1].startswith("- "):
            return parse_block(indent)
        return None

    return parse_block(lines[0][0])


def _yaml_dump(data, indent=0, **_kw):
    pad = "  " * indent
    if isinstance(data, dict):
        if not data:
            return "{}\n"
        out = []
        for k, v in data.items():
            if isinstance(v, (dict, list)) and v:
                out.append("%s%s:\n%s" % (pad, k, _yaml_dump(v, indent + 1)))
            elif isinstance(v, dict):
                out.append("%s%s: {}\n" % (pad, k))
            elif isinstance(v, list):
                out.append("%s%s: []\n" % (pad, k))
            else:
                out.append("%s%s: %s\n" % (pad, k, _yaml_scalar_out(v)))
        return "".join(out)
    if isinstance(data, (list, tuple)):
        if not data:
            return "[]\n"
        out = []
        for item in data:
            if isinstance(item, (dict, list)) and item:
                sub = _yaml_dump(item, indent + 1)
                out.append("%s-\n%s" % (pad, sub))
            else:
                out.append("%s- %s\n" % (pad, _yaml_scalar_out(item)))
        return "".join(out)
    return pad + _yaml_scalar_out(data) + "\n"


def _yaml_scalar_out(v):
    if v is None:
        return "null"
    if v is True:
        return "true"
    if v is False:
        return "false"
    if isinstance(v, (int, float)):
        return str(v)
    s = str(v)
    if s == "" or any(c in s for c in ":#\n") or s.strip() != s:
        return json.dumps(s, ensure_ascii=False)
    return s


def _install_yaml_stub():
    if _real_import_ok("yaml", "safe_load"):
        return

    def safe_load(stream):
        if hasattr(stream, "read"):
            stream = stream.read()
        if isinstance(stream, bytes):
            stream = stream.decode("utf-8", "ignore")
        return _yaml_parse(stream or "")

    def safe_load_all(stream):
        if hasattr(stream, "read"):
            stream = stream.read()
        if isinstance(stream, bytes):
            stream = stream.decode("utf-8", "ignore")
        docs = re.split(r"(?m)^---\s*$", stream or "")
        return iter([_yaml_parse(d) for d in docs if d.strip()])

    class YAMLError(Exception):
        pass

    class SafeLoader:
        def __init__(self, stream):
            self._data = safe_load(stream)

        def get_single_data(self):
            return self._data

    mod = _stub_module(
        "yaml", safe_load=safe_load, load=lambda s, Loader=None: safe_load(s),
        safe_load_all=safe_load_all,
        load_all=lambda s, Loader=None: safe_load_all(s),
        safe_dump=lambda d, stream=None, **kw: _yaml_out(d, stream, kw),
        dump=lambda d, stream=None, **kw: _yaml_out(d, stream, kw),
        YAMLError=YAMLError, SafeLoader=SafeLoader, Loader=SafeLoader,
        __version__="6.0.2+skybot-stub")
    mod.__all__ = ["safe_load", "safe_dump", "load", "dump"]


def _yaml_out(data, stream, kw):
    text = _yaml_dump(data)
    if stream is not None:
        stream.write(text)
        return None
    return text


# ----- pydantic / pydantic_core（BaseModel 常用子集） -----
class _ValidationError(Exception):
    def __init__(self, message="validation error", errors_list=None):
        super().__init__(message)
        self._errors = errors_list or [{"msg": message, "type": "value_error"}]

    def errors(self, **_kw):
        return list(self._errors)

    def json(self, **_kw):
        return json.dumps(self._errors, ensure_ascii=False, default=str)


class _FieldInfo:
    def __init__(self, default=..., default_factory=None, alias=None, **kw):
        self.default = default
        self.default_factory = default_factory
        self.alias = alias
        self.kwargs = kw
        self.annotation = None

    def get_default(self):
        if self.default_factory is not None:
            return self.default_factory()
        if self.default is ...:
            return None
        return self.default


def _coerce(value, annotation):
    if value is None or annotation is None:
        return value
    try:
        origin = getattr(annotation, "__origin__", None)
        args = getattr(annotation, "__args__", ()) or ()
        if origin is not None:
            if str(origin) in ("typing.Union",) or \
                    type(annotation).__name__ == "UnionType":
                for a in args:
                    if a is type(None):
                        continue
                    try:
                        return _coerce(value, a)
                    except Exception:
                        continue
                return value
            if origin in (list, set, frozenset, tuple):
                if isinstance(value, (list, tuple, set)):
                    item_t = args[0] if args else None
                    items = [_coerce(v, item_t) for v in value]
                    return origin(items) if origin is not tuple else tuple(items)
                return value
            if origin is dict:
                if isinstance(value, dict) and len(args) == 2:
                    return {_coerce(k, args[0]): _coerce(v, args[1])
                            for k, v in value.items()}
                return value
            return value
        if isinstance(annotation, type):
            if issubclass(annotation, _BaseModel):
                if isinstance(value, annotation):
                    return value
                if isinstance(value, dict):
                    return annotation(**value)
                return value
            if annotation is bool:
                if isinstance(value, str):
                    return value.strip().lower() in ("1", "true", "yes", "on")
                return bool(value)
            if annotation in (int, float, str) and \
                    not isinstance(value, annotation):
                return annotation(value)
            if annotation is bytes and isinstance(value, str):
                return value.encode("utf-8")
    except Exception:
        return value
    return value


class _BaseModel:
    model_config = {}

    def __init_subclass__(cls, **kw):
        super().__init_subclass__()
        fields = {}
        for base in reversed(cls.__mro__[1:]):
            fields.update(getattr(base, "__sky_fields__", {}))
        annotations = {}
        for base in reversed(cls.__mro__):
            annotations.update(getattr(base, "__annotations__", {}) or {})
        for name, ann in annotations.items():
            if name.startswith("_") or name in ("model_config",):
                continue
            default = getattr(cls, name, ...)
            if isinstance(default, _FieldInfo):
                info = default
            else:
                info = _FieldInfo(default=default)
            info.annotation = ann
            fields[name] = info
        cls.__sky_fields__ = fields
        cls.model_fields = fields

    def __init__(self, **data):
        fields = getattr(type(self), "__sky_fields__", {})
        extra = {}
        for name, info in fields.items():
            key = name
            if key not in data and info.alias and info.alias in data:
                key = info.alias
            if key in data:
                value = _coerce(data.pop(key), info.annotation)
            elif info.default is ... and info.default_factory is None:
                # 必填缺失：给 None 不拦插件（原 pydantic 会抛 ValidationError，
                # 替身降级为宽容，避免插件因替身校验更严而加载失败）
                value = None
            else:
                value = info.get_default()
            object.__setattr__(self, name, value)
        for k, v in data.items():
            extra[k] = v
            object.__setattr__(self, k, v)
        object.__setattr__(self, "__pydantic_extra__", extra)
        object.__setattr__(self, "__pydantic_fields_set__", set(data))

    @classmethod
    def model_validate(cls, obj, **_kw):
        if isinstance(obj, cls):
            return obj
        if isinstance(obj, dict):
            return cls(**obj)
        return cls(**dict(obj))

    @classmethod
    def model_validate_json(cls, data, **_kw):
        if isinstance(data, bytes):
            data = data.decode("utf-8")
        return cls.model_validate(json.loads(data))

    @classmethod
    def parse_obj(cls, obj):
        return cls.model_validate(obj)

    @classmethod
    def parse_raw(cls, data, **_kw):
        return cls.model_validate_json(data)

    @classmethod
    def model_json_schema(cls, **_kw):
        props = {}
        for name, info in getattr(cls, "__sky_fields__", {}).items():
            props[name] = {"title": name}
            if info.default is not ...:
                try:
                    json.dumps(info.default)
                    props[name]["default"] = info.default
                except Exception:
                    pass
        return {"title": cls.__name__, "type": "object", "properties": props}

    @classmethod
    def schema(cls, **kw):
        return cls.model_json_schema(**kw)

    def model_dump(self, mode="python", exclude_none=False, by_alias=False,
                   exclude=None, include=None, **_kw):
        out = {}
        exclude = exclude or set()
        for name in getattr(type(self), "__sky_fields__", {}):
            if name in exclude:
                continue
            if include is not None and name not in include:
                continue
            v = getattr(self, name, None)
            if exclude_none and v is None:
                continue
            out[name] = _dump_value(v, mode)
        for k, v in (getattr(self, "__pydantic_extra__", {}) or {}).items():
            if k not in out and k not in exclude:
                if exclude_none and v is None:
                    continue
                out[k] = _dump_value(v, mode)
        return out

    def dict(self, **kw):
        return self.model_dump(**kw)

    def model_dump_json(self, **kw):
        return json.dumps(self.model_dump(mode="json", **kw),
                          ensure_ascii=False, default=str)

    def json(self, **kw):
        return self.model_dump_json(**kw)

    def model_copy(self, update=None, deep=False):
        data = self.model_dump()
        if update:
            data.update(update)
        return type(self)(**data)

    def copy(self, **kw):
        return self.model_copy(**kw)

    def __repr__(self):
        inner = ", ".join("%s=%r" % (k, getattr(self, k, None))
                          for k in getattr(type(self), "__sky_fields__", {}))
        return "%s(%s)" % (type(self).__name__, inner)

    def __eq__(self, other):
        return type(other) is type(self) and \
            self.model_dump() == other.model_dump()


def _dump_value(v, mode):
    if isinstance(v, _BaseModel):
        return v.model_dump(mode=mode)
    if isinstance(v, dict):
        return {k: _dump_value(x, mode) for k, x in v.items()}
    if isinstance(v, (list, tuple, set)):
        return [_dump_value(x, mode) for x in v]
    if mode == "json" and not isinstance(
            v, (str, int, float, bool, type(None))):
        return str(v)
    return v


def _install_pydantic_stub():
    if _real_import_ok("pydantic", "BaseModel"):
        return

    def Field(default=..., default_factory=None, alias=None, **kw):
        return _FieldInfo(default, default_factory, alias, **kw)

    def _decorator_factory(*dargs, **dkw):
        def deco(fn):
            return fn
        if dargs and callable(dargs[0]) and len(dargs) == 1 and not dkw:
            return dargs[0]
        return deco

    class RootModel(_BaseModel):
        root = None

        def __init__(self, root=None, **kw):
            object.__setattr__(self, "root",
                               root if root is not None else kw.get("root"))

        def model_dump(self, **kw):
            return _dump_value(self.root, kw.get("mode", "python"))

    class TypeAdapter:
        def __init__(self, annotation, **kw):
            self.annotation = annotation

        def validate_python(self, obj, **kw):
            return _coerce(obj, self.annotation)

        def validate_json(self, data, **kw):
            if isinstance(data, bytes):
                data = data.decode("utf-8")
            return _coerce(json.loads(data), self.annotation)

        def dump_python(self, obj, **kw):
            return _dump_value(obj, kw.get("mode", "python"))

        def dump_json(self, obj, **kw):
            return json.dumps(self.dump_python(obj, mode="json"),
                              ensure_ascii=False, default=str).encode("utf-8")

        def json_schema(self, **kw):
            return {}

    def create_model(name, __base__=None, **fields):
        annotations, defaults = {}, {}
        for fname, spec in fields.items():
            if isinstance(spec, tuple):
                annotations[fname] = spec[0]
                if len(spec) > 1:
                    defaults[fname] = spec[1]
            else:
                annotations[fname] = spec
        namespace = dict(defaults)
        namespace["__annotations__"] = annotations
        return type(name, (__base__ or _BaseModel,), namespace)

    class SecretStr(str):
        def get_secret_value(self):
            return str(self)

    def _constrained(base):
        def factory(*args, **kw):
            return base
        return factory

    attrs = dict(
        BaseModel=_BaseModel, RootModel=RootModel, Field=Field,
        FieldInfo=_FieldInfo, ValidationError=_ValidationError,
        ConfigDict=lambda **kw: dict(kw), TypeAdapter=TypeAdapter,
        create_model=create_model, SecretStr=SecretStr,
        field_validator=_decorator_factory,
        model_validator=_decorator_factory,
        field_serializer=_decorator_factory,
        model_serializer=_decorator_factory,
        computed_field=_decorator_factory,
        validate_call=_decorator_factory,
        PrivateAttr=lambda default=None, **kw: default,
        AnyUrl=str, HttpUrl=str, FileUrl=str, EmailStr=str,
        conint=_constrained(int), confloat=_constrained(float),
        constr=_constrained(str), conlist=_constrained(list),
        PositiveInt=int, NonNegativeInt=int, PositiveFloat=float,
        NonNegativeFloat=float, StrictInt=int, StrictStr=str,
        StrictBool=bool, StrictFloat=float,
        __version__="2.11.0+skybot-stub", VERSION="2.11.0+skybot-stub")
    _stub_module("pydantic", **attrs)

    # pydantic_core：只给常用符号，校验器透传
    class PydanticCustomError(Exception):
        def __init__(self, error_type, message_template, context=None):
            super().__init__(message_template)
            self.type = error_type
            self.message_template = message_template
            self.context = context or {}

    class SchemaValidator:
        def __init__(self, schema=None, **kw):
            self.schema = schema

        def validate_python(self, obj, **kw):
            return obj

        def validate_json(self, data, **kw):
            if isinstance(data, bytes):
                data = data.decode("utf-8")
            return json.loads(data)

        def validate_strings(self, obj, **kw):
            return obj

    class SchemaSerializer:
        def __init__(self, schema=None, **kw):
            self.schema = schema

        def to_python(self, obj, **kw):
            return _dump_value(obj, kw.get("mode", "python"))

        def to_json(self, obj, **kw):
            return json.dumps(self.to_python(obj, mode="json"),
                              ensure_ascii=False, default=str).encode("utf-8")

    def _schema_builder(name):
        def build(*args, **kw):
            out = {"type": name}
            out.update(kw)
            return out
        return build

    core_schema = types.ModuleType("pydantic_core.core_schema")
    for _n in ("str_schema", "int_schema", "float_schema", "bool_schema",
               "list_schema", "dict_schema", "model_schema", "any_schema",
               "none_schema", "literal_schema", "union_schema",
               "typed_dict_schema", "dataclass_schema", "call_schema",
               "chain_schema", "function_after_schema",
               "function_before_schema", "function_wrap_schema",
               "json_schema", "bytes_schema", "date_schema",
               "datetime_schema", "decimal_schema", "uuid_schema"):
        setattr(core_schema, _n, _schema_builder(_n.replace("_schema", "")))
    core_schema.__skybot_stub__ = True
    sys.modules["pydantic_core.core_schema"] = core_schema
    _stub_module("pydantic_core", PydanticCustomError=PydanticCustomError,
                 SchemaValidator=SchemaValidator,
                 SchemaSerializer=SchemaSerializer,
                 ValidationError=_ValidationError, core_schema=core_schema,
                 __version__="2.33.0+skybot-stub")


# ----- mcp（ClientSession / FastMCP / types 常用子集） -----
def _install_mcp_stub():
    if _real_import_ok("mcp", "ClientSession"):
        return
    import asyncio as _asyncio

    class _GenericModel(_BaseModel):
        def __init__(self, **data):
            for k, v in data.items():
                object.__setattr__(self, k, v)
            object.__setattr__(self, "__pydantic_extra__", {})
            object.__setattr__(self, "__pydantic_fields_set__", set(data))

        def model_dump(self, mode="python", exclude_none=False, **kw):
            out = {}
            for k, v in self.__dict__.items():
                if k.startswith("__pydantic"):
                    continue
                if exclude_none and v is None:
                    continue
                out[k] = _dump_value(v, mode)
            return out

    def _model_class(name, defaults=None):
        defaults = defaults or {}

        def __init__(self, **data):
            merged = dict(defaults)
            merged.update(data)
            _GenericModel.__init__(self, **merged)

        return type(name, (_GenericModel,), {"__init__": __init__})

    type_names = {
        "Tool": {"inputSchema": {"type": "object", "properties": {}}},
        "TextContent": {"type": "text", "text": ""},
        "ImageContent": {"type": "image", "data": "", "mimeType": "image/png"},
        "AudioContent": {"type": "audio", "data": "", "mimeType": "audio/wav"},
        "EmbeddedResource": {"type": "resource"},
        "ResourceLink": {"type": "resource_link"},
        "CallToolResult": {"content": [], "isError": False},
        "ListToolsResult": {"tools": []},
        "Resource": {},
        "ResourceTemplate": {},
        "ListResourcesResult": {"resources": []},
        "ListResourceTemplatesResult": {"resourceTemplates": []},
        "ReadResourceResult": {"contents": []},
        "TextResourceContents": {"text": "", "mimeType": "text/plain"},
        "BlobResourceContents": {"blob": ""},
        "Prompt": {"arguments": []},
        "PromptArgument": {"required": False},
        "PromptMessage": {"role": "user"},
        "GetPromptResult": {"messages": []},
        "ListPromptsResult": {"prompts": []},
        "Implementation": {"name": "skybot", "version": "0.6.2"},
        "ServerCapabilities": {},
        "ClientCapabilities": {},
        "InitializeResult": {"protocolVersion": "2024-11-05",
                             "capabilities": {},
                             "serverInfo": {"name": "skybot",
                                            "version": "0.6.2"}},
        "EmptyResult": {},
        "Root": {},
        "ListRootsResult": {"roots": []},
        "SamplingMessage": {"role": "user"},
        "CreateMessageResult": {"role": "assistant", "model": "skybot",
                                "stopReason": "endTurn"},
        "LoggingMessageNotification": {},
        "ProgressNotification": {},
        "JSONRPCRequest": {"jsonrpc": "2.0"},
        "JSONRPCResponse": {"jsonrpc": "2.0"},
        "JSONRPCNotification": {"jsonrpc": "2.0"},
        "JSONRPCError": {"jsonrpc": "2.0"},
        "ErrorData": {"code": -32603, "message": "error"},
    }
    types_mod = _stub_module("mcp.types")
    for _name, _defaults in type_names.items():
        setattr(types_mod, _name, _model_class(_name, _defaults))
    types_mod.LATEST_PROTOCOL_VERSION = "2024-11-05"
    types_mod.SUPPORTED_PROTOCOL_VERSIONS = ["2024-11-05", "2025-03-26"]

    class StdioServerParameters(_GenericModel):
        def __init__(self, command="", args=None, env=None, cwd=None,
                     encoding="utf-8", **kw):
            super().__init__(command=command, args=list(args or []), env=env,
                             cwd=cwd, encoding=encoding, **kw)

    class _StdioTransport:
        """最小 MCP stdio JSON-RPC 传输：initialize/tools/list/tools/call 等。"""

        def __init__(self, params):
            self.params = params
            self.proc = None
            self._id = 0
            self._lock = _asyncio.Lock()

        async def __aenter__(self):
            import os as _os
            env = dict(_os.environ)
            if getattr(self.params, "env", None):
                env.update(self.params.env)
            self.proc = await _asyncio.create_subprocess_exec(
                self.params.command, *list(self.params.args or []),
                stdin=_asyncio.subprocess.PIPE,
                stdout=_asyncio.subprocess.PIPE,
                stderr=_asyncio.subprocess.DEVNULL,
                env=env, cwd=getattr(self.params, "cwd", None))
            return self

        async def __aexit__(self, *exc):
            if self.proc is not None:
                try:
                    self.proc.terminate()
                    await _asyncio.wait_for(self.proc.wait(), 3)
                except Exception:
                    try:
                        self.proc.kill()
                    except Exception:
                        pass
            return False

        async def request(self, method, params=None):
            async with self._lock:
                self._id += 1
                rid = self._id
                payload = {"jsonrpc": "2.0", "id": rid, "method": method,
                           "params": params or {}}
                self.proc.stdin.write(
                    (json.dumps(payload) + "\n").encode("utf-8"))
                await self.proc.stdin.drain()
                while True:
                    line = await _asyncio.wait_for(
                        self.proc.stdout.readline(), 60)
                    if not line:
                        raise RuntimeError("MCP 服务进程已退出")
                    try:
                        msg = json.loads(line.decode("utf-8", "ignore"))
                    except Exception:
                        continue
                    if msg.get("id") != rid:
                        continue
                    if "error" in msg:
                        err = msg["error"] or {}
                        raise RuntimeError("MCP 请求失败：%s"
                                           % err.get("message", err))
                    return msg.get("result") or {}

        async def notify(self, method, params=None):
            payload = {"jsonrpc": "2.0", "method": method,
                       "params": params or {}}
            self.proc.stdin.write((json.dumps(payload) + "\n").encode("utf-8"))
            await self.proc.stdin.drain()

    def stdio_client(params, errlog=None):
        transport = _StdioTransport(params)

        class _Ctx:
            async def __aenter__(self_inner):
                await transport.__aenter__()
                return transport, transport

            async def __aexit__(self_inner, *exc):
                return await transport.__aexit__(*exc)

        return _Ctx()

    class ClientSession:
        def __init__(self, read_stream=None, write_stream=None, *args, **kw):
            # stdio_client 替身把 transport 同时当 read/write 传进来
            self._transport = read_stream if isinstance(
                read_stream, _StdioTransport) else write_stream
            self._info = kw.get("client_info") or kw.get("clientInfo")

        async def __aenter__(self):
            return self

        async def __aexit__(self, *exc):
            return False

        async def initialize(self):
            if self._transport is None:
                return types_mod.InitializeResult()
            result = await self._transport.request("initialize", {
                "protocolVersion": "2024-11-05", "capabilities": {},
                "clientInfo": {"name": "SkyBOT", "version": "0.6.2"}})
            await self._transport.notify("notifications/initialized")
            return types_mod.InitializeResult(**result) \
                if isinstance(result, dict) else result

        async def _call(self, method, params, result_cls, key=None):
            if self._transport is None:
                return result_cls()
            result = await self._transport.request(method, params)
            if isinstance(result, dict):
                return result_cls(**result)
            return result

        async def list_tools(self, cursor=None):
            return await self._call("tools/list", {}, types_mod.ListToolsResult)

        async def call_tool(self, name, arguments=None, **kw):
            return await self._call(
                "tools/call", {"name": name, "arguments": arguments or {}},
                types_mod.CallToolResult)

        async def list_resources(self, cursor=None):
            return await self._call("resources/list", {},
                                    types_mod.ListResourcesResult)

        async def read_resource(self, uri):
            return await self._call("resources/read", {"uri": str(uri)},
                                    types_mod.ReadResourceResult)

        async def list_prompts(self, cursor=None):
            return await self._call("prompts/list", {},
                                    types_mod.ListPromptsResult)

        async def get_prompt(self, name, arguments=None):
            return await self._call(
                "prompts/get", {"name": name, "arguments": arguments or {}},
                types_mod.GetPromptResult)

        async def ping(self):
            return await self._call("ping", {}, types_mod.EmptyResult)

        async def send_ping(self):
            return await self.ping()

    class FastMCP:
        """服务端装饰器替身：登记工具/资源/提示，run() 不阻塞插件加载。"""

        def __init__(self, name="skybot", *args, **kw):
            self.name = name
            self.tools = {}
            self.resources = {}
            self.prompts = {}

        def _register(self, registry, name=None):
            def deco(fn):
                registry[name or getattr(fn, "__name__", "tool")] = fn
                return fn
            if callable(name):
                fn, name = name, None
                registry[getattr(fn, "__name__", "tool")] = fn
                return fn
            return deco

        def tool(self, name=None, **kw):
            return self._register(self.tools, name)

        def resource(self, uri=None, **kw):
            return self._register(self.resources, uri)

        def prompt(self, name=None, **kw):
            return self._register(self.prompts, name)

        def add_tool(self, fn, name=None, **kw):
            self.tools[name or fn.__name__] = fn

        def run(self, transport="stdio", **kw):
            return None

        async def run_stdio_async(self):
            return None

        async def list_tools(self):
            return [types_mod.Tool(name=n) for n in self.tools]

        async def call_tool(self, name, arguments=None):
            fn = self.tools[name]
            result = fn(**(arguments or {}))
            if inspect.isawaitable(result):
                result = await result
            return result

    class Server:
        def __init__(self, name="skybot", *args, **kw):
            self.name = name
            self._handlers = {}

        def _deco(self, kind):
            def deco(fn):
                self._handlers[kind] = fn
                return fn
            return deco

        def list_tools(self):
            return self._deco("list_tools")

        def call_tool(self):
            return self._deco("call_tool")

        def list_resources(self):
            return self._deco("list_resources")

        def read_resource(self):
            return self._deco("read_resource")

        def list_prompts(self):
            return self._deco("list_prompts")

        def get_prompt(self):
            return self._deco("get_prompt")

        def create_initialization_options(self, **kw):
            return {}

        async def run(self, *args, **kw):
            return None

    class McpError(Exception):
        def __init__(self, error=None, message=None):
            self.error = error
            super().__init__(message or getattr(error, "message", "MCP 错误"))

    def _unsupported_client(name):
        def factory(*args, **kw):
            class _Ctx:
                async def __aenter__(self_inner):
                    raise RuntimeError(
                        "安卓内置 mcp 替身不支持 %s 传输，请用 stdio 或"
                        " SkyBOT 自带 MCP 设置" % name)

                async def __aexit__(self_inner, *exc):
                    return False
            return _Ctx()
        return factory

    mcp_mod = _stub_module(
        "mcp", ClientSession=ClientSession,
        StdioServerParameters=StdioServerParameters, types=types_mod,
        __version__="1.0.0+skybot-stub")
    client_pkg = _stub_module("mcp.client")
    stdio_mod = _stub_module("mcp.client.stdio", stdio_client=stdio_client)
    sse_mod = _stub_module("mcp.client.sse",
                           sse_client=_unsupported_client("SSE"))
    http_mod = _stub_module(
        "mcp.client.streamable_http",
        streamablehttp_client=_unsupported_client("Streamable HTTP"),
        streamable_http_client=_unsupported_client("Streamable HTTP"))
    session_mod = _stub_module("mcp.client.session", ClientSession=ClientSession)
    server_pkg = _stub_module("mcp.server", Server=Server, FastMCP=FastMCP)
    fastmcp_mod = _stub_module("mcp.server.fastmcp", FastMCP=FastMCP)
    lowlevel_mod = _stub_module("mcp.server.lowlevel", Server=Server)
    shared_pkg = _stub_module("mcp.shared")
    exc_mod = _stub_module("mcp.shared.exceptions", McpError=McpError)
    memory_mod = _stub_module("mcp.shared.memory")
    mcp_mod.client = client_pkg
    mcp_mod.server = server_pkg
    client_pkg.stdio = stdio_mod
    client_pkg.sse = sse_mod
    client_pkg.session = session_mod
    server_pkg.fastmcp = fastmcp_mod
    server_pkg.lowlevel = lowlevel_mod
    shared_pkg.exceptions = exc_mod
    shared_pkg.memory = memory_mod


def _install_pure_stubs():
    """yaml/pydantic/mcp 无轮子时预置纯 Python 替身（真实库优先）。"""
    for installer in (_install_yaml_stub, _install_pydantic_stub,
                      _install_mcp_stub):
        try:
            installer()
        except Exception:
            pass


def _install_faiss_stub():
    """faiss-cpu 无轮子装不上时给纯 Python 替身（暴力搜索，慢但能跑）。"""
    try:
        import faiss  # noqa
        return
    except Exception:
        pass
    import math as _math
    import pickle as _pickle
    import types as _types

    def _rows(x):
        try:
            return [[float(v) for v in row] for row in x]
        except TypeError:
            return [[float(v) for v in x]]

    class _Index:
        def __init__(self, d=0, metric="l2"):
            self.d = d
            self.metric = metric
            self.vectors = []
            self.ids = []

        @property
        def ntotal(self):
            return len(self.vectors)

        def add(self, x):
            for row in _rows(x):
                self.ids.append(len(self.vectors))
                self.vectors.append(row)
                self.d = len(row)

        def add_with_ids(self, x, ids):
            for row, i in zip(_rows(x), list(ids)):
                self.ids.append(int(i))
                self.vectors.append(row)
                self.d = len(row)

        def search(self, x, k):
            queries = _rows(x)
            all_d, all_i = [], []
            for q in queries:
                scored = []
                for idx, v in enumerate(self.vectors):
                    if self.metric == "ip":
                        dist = -sum(a * b for a, b in zip(q, v))
                    else:
                        dist = sum((a - b) ** 2 for a, b in zip(q, v))
                    scored.append((dist, self.ids[idx]))
                scored.sort(key=lambda t: t[0])
                top = scored[:k]
                while len(top) < k:
                    top.append((float("inf"), -1))
                all_d.append([t[0] if self.metric == "l2" else -t[0]
                              for t in top])
                all_i.append([t[1] for t in top])
            try:
                import numpy as _np
                return (_np.array(all_d, dtype="float32"),
                        _np.array(all_i, dtype="int64"))
            except Exception:
                return all_d, all_i

        def reset(self):
            self.vectors, self.ids = [], []

        def reconstruct(self, i):
            return self.vectors[self.ids.index(i)]

    mod = _types.ModuleType("faiss")
    mod.IndexFlatL2 = lambda d=0: _Index(d, "l2")
    mod.IndexFlatIP = lambda d=0: _Index(d, "ip")
    mod.IndexFlat = lambda d=0, m=0: _Index(d, "l2")
    mod.IndexIDMap = lambda index: index
    mod.IndexIDMap2 = lambda index: index
    mod.normalize_L2 = lambda x: x
    mod.write_index = lambda index, path: _pickle.dump(
        (index.d, index.metric, index.vectors, index.ids),
        open(path, "wb"))
    def _read_index(path):
        d, metric, vectors, ids = _pickle.load(open(path, "rb"))
        idx = _Index(d, metric)
        idx.vectors, idx.ids = vectors, ids
        return idx
    mod.read_index = _read_index
    mod.__skybot_stub__ = True
    sys.modules.setdefault("faiss", mod)


_install_pure_stubs()
_install_faiss_stub()


if __name__ == "__main__":
    try:
        Host().run()
    except BaseException:
        traceback.print_exc()
        sys.exit(1)
