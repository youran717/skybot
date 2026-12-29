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
        self._host.web_apis.setdefault(self.plugin_id, []).append(
            (str(route), view_handler, list(methods or ["GET", "POST"]), desc))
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
        base = os.path.join(os.environ.get("HOME", "."), "pyplugins")
        if plugin_name:
            return os.path.join(base, str(plugin_name))
        return base


# ---------------- astrbot.api.web（插件 Pages 后端） ----------------
import threading as _threading
_web_local = _threading.local()

class PluginUploadFile:
    def __init__(self, filename="", data=b"", content_type=""):
        self.filename = filename
        self._data = data or b""
        self.content_type = content_type
    async def read(self):
        return self._data
    def save(self, path):
        with open(path, "wb") as f:
            f.write(self._data)

class _WebResponse:
    def __init__(self, data=None, status=200, content_type="application/json",
                 filename="", stream=None):
        self.data = data; self.status = status
        self.content_type = content_type; self.filename = filename
        self.stream = stream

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

class _WebRequest:
    def __init__(self, method="GET", path="", query=None, body=None,
                 headers=None, plugin_name="", files=None, form=None):
        self.method = method; self.path = path
        self.query = _Query(query or {}); self.args = self.query
        self._body = body; self.headers = headers or {}
        self.plugin_name = plugin_name
        self._files = files or {}; self._form = form or {}
    async def json(self, default=None, **kw):
        return self._body if isinstance(self._body, (dict, list)) else (default if default is not None else {})
    async def files(self):
        return self._files
    async def form(self):
        return self._form
    async def get_data(self, as_text=False):
        import json as _j
        raw = _j.dumps(self._body or {}).encode()
        return raw.decode() if as_text else raw

class _RequestProxy:
    def _cur(self):
        r = getattr(_web_local, "request", None)
        if r is None:
            raise RuntimeError("request 只能在插件 Web API handler 里用")
        return r
    def __getattr__(self, name):
        return getattr(self._cur(), name)

request = _RequestProxy()

def _match_web_route(route, endpoint):
    """route /<plugin>/items/<id> 或 /items/<path:rest> 对 endpoint items/123。"""
    r = [x for x in str(route).strip("/").split("/") if x]
    e = [x for x in str(endpoint).strip("/").split("/") if x]
    # 去掉插件名前缀段（第一段非动态且 endpoint 不以它开头时）
    if r and e and not r[0].startswith("<") and r[0] != e[0]:
        r = r[1:]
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
        finally:
            _web_local.request = None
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
                 "message": "插件没有注册这个 Web API：" + str(endpoint)}, \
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
    api.star = None
    api.event = None

    star_mod = types.ModuleType("astrbot.api.star")
    star_mod.Star = Star
    star_mod.Context = Context
    star_mod.register = register
    star_mod.StarTools = StarTools

    event_mod = types.ModuleType("astrbot.api.event")
    event_mod.filter = filter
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
    core_filter = types.ModuleType("astrbot.core.star.filter")
    core_filter.__path__ = []
    for sub in ("command", "command_group", "regex", "event_message_type",
                "permission_type", "platform_adapter_type"):
        m = types.ModuleType("astrbot.core.star.filter." + sub)
        m.filter = filter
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


if __name__ == "__main__":
    try:
        Host().run()
    except BaseException:
        traceback.print_exc()
        sys.exit(1)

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


_install_faiss_stub()
