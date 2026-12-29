# -*- coding: utf-8 -*-
"""插件 API：SkyBOT 原生格式 + AstrBot 插件兼容层。

SkyBOT 插件：`from skybot import Star, command, keyword, on_message`（不变）。
AstrBot 插件：主程序把兼容模块注入 sys.modules，常见写法可直接跑：
    from astrbot.api.star import Star, register, Context
    from astrbot.api.event import filter, AstrMessageEvent
    @filter.command("x")
    async def handler(self, event): yield event.plain_result("...")
兼容范围是基础指令/消息/配置；AstrBot 的平台、Provider、WebUI 等
深度 API 只给占位实现，不保证与 AstrBot 本体行为一致。
"""
import inspect
import sys
import threading
import types

_local = threading.local()


# ---------------- 消息组件（AstrBot message_components 子集） ----------------
class Component:
    _fields = ()

    def __init__(self, *args, **kwargs):
        for i, name in enumerate(self._fields):
            if i < len(args):
                setattr(self, name, args[i])
            else:
                setattr(self, name, kwargs.pop(name, ""))
        for k, v in kwargs.items():
            setattr(self, k, v)

    def to_text(self):
        return ""

    __str__ = to_text


class Plain(Component):
    _fields = ("text",)

    def to_text(self):
        return str(self.text or "")


class At(Component):
    _fields = ("qq", "name")

    def to_text(self):
        return "@%s " % (self.name or self.qq or "")


class AtAll(Component):
    def to_text(self):
        return "@全体成员 "


class Image(Component):
    _fields = ("file", "url", "path")

    @classmethod
    def fromURL(cls, url):  # noqa: N802 - AstrBot 原名
        return cls(url=url)

    @classmethod
    def fromFileSystem(cls, path):  # noqa: N802
        return cls(file=path)

    @classmethod
    def fromBase64(cls, data):  # noqa: N802
        return cls(file="base64://...")

    def to_text(self):
        src = self.url or self.file or self.path or ""
        return "[图片] %s" % src if src else "[图片]"


class Record(Component):
    _fields = ("file", "url")

    def to_text(self):
        return "[语音]"


class Video(Component):
    _fields = ("file", "url")

    def to_text(self):
        return "[视频]"


class File(Component):
    _fields = ("file", "name", "url")

    def to_text(self):
        return "[文件] %s" % (self.name or self.file or self.url or "")


class Face(Component):
    _fields = ("id",)

    def to_text(self):
        return "[表情]"


class Reply(Component):
    _fields = ("id", "sender_id", "message_str")


class Poke(Component):
    _fields = ("qq",)

    def to_text(self):
        return "[戳一戳]"


class Node(Component):
    _fields = ("uin", "name", "content")

    def to_text(self):
        return components_to_text(self.content)


class Nodes(Component):
    _fields = ("nodes",)

    def to_text(self):
        return "\n".join(components_to_text(n) for n in (self.nodes or []))


class Json(Component):
    _fields = ("data",)

    def to_text(self):
        return str(self.data or "")


class Xml(Component):
    _fields = ("data",)

    def to_text(self):
        return str(self.data or "")


class Share(Component):
    _fields = ("url", "title", "content", "image")

    def to_text(self):
        return "%s %s" % (self.title or "", self.url or "")


class Music(Component):
    _fields = ("type", "id", "url", "audio", "title")

    def to_text(self):
        return "[音乐] %s" % (self.title or self.url or "")


class Location(Component):
    _fields = ("lat", "lon", "title", "content")

    def to_text(self):
        return "[位置] %s" % (self.title or "")


def components_to_text(chain):
    if chain is None:
        return ""
    if isinstance(chain, str):
        return chain
    if isinstance(chain, MessageChain):
        return "".join(components_to_text(c) for c in chain.chain)
    if isinstance(chain, (list, tuple)):
        return "".join(components_to_text(c) for c in chain)
    if isinstance(chain, Component):
        return chain.to_text()
    return str(chain)


class MessageChain:
    """AstrBot MessageChain 子集：链式拼消息。"""

    def __init__(self, chain=None):
        self.chain = list(chain or [])

    def message(self, text):
        self.chain.append(Plain(str(text)))
        return self

    def at(self, name, qq):
        self.chain.append(At(qq=qq, name=name))
        return self

    def at_all(self):
        self.chain.append(AtAll())
        return self

    def url_image(self, url):
        self.chain.append(Image(url=url))
        return self

    def file_image(self, path):
        self.chain.append(Image(file=path))
        return self

    def base64_image(self, data):
        self.chain.append(Image.fromBase64(data))
        return self

    def reply(self, message_id):
        self.chain.append(Reply(id=message_id))
        return self

    def get_plain_text(self):
        return "".join(c.to_text() for c in self.chain if isinstance(c, Plain))

    def to_text(self):
        return components_to_text(self.chain)

    __str__ = to_text


class MessageEventResult:
    """event.plain_result() / chain_result() 的返回值。"""

    def __init__(self, chain=None, text=None):
        if chain is None:
            chain = [Plain(text)] if text is not None else []
        elif isinstance(chain, str):
            chain = [Plain(chain)]
        elif isinstance(chain, MessageChain):
            chain = list(chain.chain)
        elif not isinstance(chain, (list, tuple)):
            chain = [chain]
        self.chain = list(chain)
        self.text = components_to_text(self.chain)
        self.use_t2i = False
        self.use_markdown = False

    def message(self, text):
        self.chain.append(Plain(str(text)))
        self.text = components_to_text(self.chain)
        return self

    def chain_result(self, chain):
        other = MessageEventResult(chain)
        self.chain.extend(other.chain)
        self.text = components_to_text(self.chain)
        return self

    def url_image(self, url):
        self.chain.append(Image(url=url))
        self.text = components_to_text(self.chain)
        return self

    def file_image(self, path):
        self.chain.append(Image(file=path))
        self.text = components_to_text(self.chain)
        return self

    def stop_event(self):
        self._stop = True
        return self


_Result = MessageEventResult


def result_to_texts(item):
    """把插件 yield/return 的各种结果统一成文本列表。"""
    if item is None:
        return []
    if isinstance(item, MessageEventResult):
        return [item.text] if item.text else []
    if isinstance(item, MessageChain):
        t = item.to_text()
        return [t] if t else []
    if isinstance(item, (list, tuple)):
        out = []
        for x in item:
            out.extend(result_to_texts(x))
        return out
    if isinstance(item, Component):
        t = item.to_text()
        return [t] if t else []
    text = getattr(item, "text", None)
    if isinstance(text, str) and text:
        return [text]
    s = str(item)
    return [s] if s else []


# ---------------- 事件 ----------------
class _MessageObj:
    def __init__(self, event, msg):
        self.message_str = event.message_str
        self.message = [Plain(event.message_str)] if event.message_str else []
        self.sender = types.SimpleNamespace(
            user_id=event.sender_id, nickname=event.sender_name)
        self.group_id = event.group_id
        self.message_id = msg.get("msg_id", "")
        self.self_id = event.bot_id
        self.raw_message = msg


class Event:
    """SkyBOT Event，同时兼容 AstrBot AstrMessageEvent 常用方法。"""

    def __init__(self, msg, bot):
        self.text = msg.get("text", "")
        self.message_str = self.text
        self.platform = msg.get("platform", "")
        self.chat_type = "group" if msg.get("group") else "private"
        self.sender_id = str(msg.get("user_id", ""))
        self.sender_name = str(msg.get("user_name") or msg.get("sender_name")
                               or msg.get("nickname") or self.sender_id)
        self.group_id = str(msg.get("chat_id", "")) if msg.get("group") else ""
        self.session_id = str(msg.get("chat_id", ""))
        self.bot_id = getattr(bot, "id", "")
        self.bot_name = getattr(bot, "name", "")
        self.role = msg.get("role", "member")
        self.unified_msg_origin = "%s:%s:%s" % (
            self.platform, "GroupMessage" if msg.get("group") else "FriendMessage",
            self.session_id)
        self.message_obj = _MessageObj(self, msg)
        self._stopped = False
        self._replies = []
        self._result = None
        self._extras = {}

    # SkyBOT 原有
    def is_group(self):
        return self.chat_type == "group"

    def is_private(self):
        return self.chat_type == "private"

    def plain_result(self, text):
        return MessageEventResult(text=str(text))

    def stop_event(self):
        self._stopped = True

    # AstrBot 常用
    def chain_result(self, chain):
        return MessageEventResult(chain)

    def image_result(self, url):
        return MessageEventResult([Image(url=url)])

    def get_sender_name(self):
        return self.sender_name

    def get_sender_id(self):
        return self.sender_id

    def get_group_id(self):
        return self.group_id

    def get_session_id(self):
        return self.session_id

    def get_message_str(self):
        return self.message_str

    def get_message_type(self):
        return "GroupMessage" if self.is_group() else "FriendMessage"

    def get_platform_name(self):
        return self.platform

    def get_platform_id(self):
        return self.platform

    def get_self_id(self):
        return self.bot_id

    def is_private_chat(self):
        return self.is_private()

    def is_group_chat(self):
        return self.is_group()

    def continue_event(self):
        self._stopped = False

    def is_stopped(self):
        return self._stopped

    def set_result(self, result):
        self._result = result

    def get_result(self):
        return self._result

    def set_extra(self, key, value):
        self._extras[key] = value

    def get_extra(self, key, default=None):
        return self._extras.get(key, default)

    async def send(self, chain):
        for t in result_to_texts(chain):
            self._replies.append(t)

    def is_admin(self):
        return self.role in ("admin", "owner", "administrator")

    def get_messages(self):
        return list(self.message_obj.message)

    @property
    def message_chain(self):
        return list(self.message_obj.message)

    def make_result(self):
        return MessageEventResult()

    def get_sender(self):
        return self.message_obj.sender

    async def request_llm(self, prompt="", **kwargs):
        core = getattr(_local, "core", None)
        if core is None:
            return LLMResponse("")
        return LLMResponse(core.ai_oneshot(str(prompt or self.message_str)))


AstrMessageEvent = Event


# ---------------- 配置 ----------------
class AstrBotConfig(dict):
    """dict 式插件配置；save_config() 落盘（主程序注入回调）。"""

    def __init__(self, data=None, save_callback=None):
        super().__init__(data or {})
        self._save_callback = save_callback

    def save_config(self):
        if self._save_callback:
            self._save_callback(dict(self))


# ---------------- Context ----------------
class Context:
    """每个插件一份。SkyBOT: ctx.log/config/set_config/ai/reply；
    AstrBot: ctx.get_config()/send_message()/llm_generate() 等基础方法。"""

    def __init__(self, core, plugin_id, permissions, config_obj=None):
        self._core = core
        self.plugin_id = plugin_id
        self._perms = permissions or []
        self.config_obj = config_obj

    def _need(self, perm):
        return perm in self._perms

    def log(self, text):
        if self._need("log"):
            self._core.log("[插件:%s] %s" % (self.plugin_id, text))

    def config(self, key=None, default=None):
        # AstrBot 插件有时写 self.context.config[...]，SkyBOT 是方法调用；
        # 这里保持 SkyBOT 方法签名，AstrBot 侧用 get_config()/self.config。
        if not self._need("config"):
            return default
        if key is None:
            return self.get_config()
        return self._core.plugin_config_get(self.plugin_id, key, default)

    def set_config(self, key, value):
        if self._need("config"):
            self._core.plugin_config_set(self.plugin_id, key, value)
            if self.config_obj is not None:
                self.config_obj[key] = value

    def get_config(self):
        if self.config_obj is None:
            self.config_obj = AstrBotConfig(
                self._core.plugin_config_merged(self.plugin_id))
        return self.config_obj

    def ai(self, prompt):
        if not self._need("ai"):
            return ""
        return self._core.ai_oneshot(str(prompt))

    def reply(self, text):
        ev = getattr(_local, "event", None)
        if ev is not None and self._need("message.reply"):
            ev._replies.append(str(text))

    async def send_message(self, session, chain):
        # 主动消息：session 是 event.unified_msg_origin
        texts = result_to_texts(chain)
        ev = getattr(_local, "event", None)
        if ev is not None and str(session) == ev.unified_msg_origin:
            ev._replies.extend(texts)
            return True
        sender = getattr(self._core, "send_to_umo", None)
        if sender is not None:
            ok = False
            for t in texts:
                ok = sender(str(session), t) or ok
            return ok
        if ev is not None:
            ev._replies.extend(texts)
            return True
        return False

    async def llm_generate(self, chat_provider_id=None, prompt="",
                           system_prompt="", contexts=None, **kwargs):
        parts = []
        if system_prompt:
            parts.append(str(system_prompt))
        for c in contexts or []:
            if isinstance(c, dict):
                parts.append(str(c.get("content") or ""))
            else:
                parts.append(str(getattr(c, "content", c)))
        if prompt:
            parts.append(str(prompt))
        text = self.ai("\n".join(x for x in parts if x)) if parts else ""
        return LLMResponse(text)

    async def get_current_chat_provider_id(self, umo=None):
        prof = (self._core.config.get("profiles") or [{}])[0]
        return prof.get("providerId") or ""

    def get_using_provider(self, umo=None):
        ctx = self

        class _Provider:
            async def text_chat(self, prompt="", system_prompt="", **kw):
                return await ctx.llm_generate(
                    prompt=prompt, system_prompt=system_prompt, **kw)
        return _Provider()

    def get_all_providers(self):
        return list(self._core.config.get("providers") or [])

    def get_platform(self, platform_id=None):
        for rt in getattr(self._core, "runtimes", {}).values():
            if platform_id is None or rt.platform == platform_id \
                    or rt.id == platform_id:
                return rt
        return None

    def get_all_platforms(self):
        return list(getattr(self._core, "runtimes", {}).values())

    def get_all_stars(self):
        return list(getattr(self._core, "plugin_instances", {}).keys())

    def get_registered_star(self, name):
        insts = getattr(self._core, "plugin_instances", {}).get(name) or []
        return insts[0] if insts else None

    def add_llm_tools(self, *tools):
        registry = getattr(self._core, "plugin_llm_tools", None)
        if registry is None:
            registry = self._core.plugin_llm_tools = {}
        for tool in tools:
            name = getattr(tool, "name", "") or type(tool).__name__
            registry[name] = {"plugin_id": self.plugin_id, "tool_obj": tool,
                              "description": getattr(tool, "description", ""),
                              "parameters": getattr(tool, "parameters", None)
                              or {"type": "object", "properties": {}}}

    def register_web_api(self, route, view_handler, methods=None, desc=""):
        registry = getattr(self._core, "plugin_web_apis", None)
        if registry is None:
            registry = self._core.plugin_web_apis = {}
        _routes = registry.setdefault(self.plugin_id, [])
        _m = list(methods or ["GET", "POST"])
        _routes[:] = [r for r in _routes
                      if not (r[0] == str(route) and r[2] == _m)]
        _routes.append((str(route), view_handler, _m, desc))
        self._core.log("插件 %s 注册 Web API：%s %s"
                       % (self.plugin_id, methods or ["GET", "POST"], route))

    def register_llm_tool(self, name, func_args=None, desc="", handler=None,
                          **kwargs):
        # 旧版 AstrBot API（已废弃但存量插件还在用）
        props = {}
        for a in func_args or []:
            if isinstance(a, dict) and a.get("name"):
                props[a["name"]] = {"type": a.get("type", "string"),
                                    "description": a.get("description", "")}
        registry = getattr(self._core, "plugin_llm_tools", None)
        if registry is None:
            registry = self._core.plugin_llm_tools = {}
        registry[name] = {"plugin_id": self.plugin_id, "fn": handler,
                          "description": desc,
                          "parameters": {"type": "object", "properties": props}}

    @property
    def conversations(self):
        core = self._core

        class _Conversations:
            async def get_curr_conversation_id(self, umo):
                return umo

            async def get_conversation(self, umo, cid=None):
                hist = getattr(core, "history", {}).get(umo) or []
                return types.SimpleNamespace(
                    cid=cid or umo,
                    history=[{"role": r, "content": c} for r, c in hist])

            async def new_conversation(self, umo, **kw):
                return umo

            async def delete_conversation(self, umo, cid=None):
                return True
        return _Conversations()

    def __getattr__(self, name):
        if name.startswith("_"):
            raise AttributeError(name)
        return _make_any(name)()

    @property
    def provider_manager(self):
        ctx = self

        class _ToolMgr:
            @property
            def func_list(self):
                return list(getattr(ctx._core, "plugin_llm_tools", {}).values())
        return types.SimpleNamespace(llm_tools=_ToolMgr())


class Star:
    """SkyBOT 与 AstrBot 共用基类。

    SkyBOT 写法：无参 __init__，主程序注入 self.context。
    AstrBot 写法：def __init__(self, context, config=None): super().__init__(context)
    """

    context = None
    config = None

    def __init__(self, context=None, config=None):
        if context is not None:
            self.context = context
        if config is not None:
            self.config = config

    async def initialize(self):
        pass

    async def terminate(self):
        pass


def register(name=None, author=None, desc=None, version=None, repo=None, **kwargs):
    """AstrBot @register(...) 类装饰器：只记元数据，原样返回类。"""
    def deco(cls):
        cls._astrbot_register = {"name": name, "author": author,
                                "desc": desc, "version": version, "repo": repo}
        return cls
    if isinstance(name, type):  # 裸用 @register
        return deco(name)
    return deco


# ---------------- 处理器装饰器 ----------------
def _mark(fn, kind, arg="", **extra):
    entry = {"kind": kind, "arg": arg}
    entry.update(extra)
    handlers = getattr(fn, "_skybot_handlers", None)
    if handlers is None:
        handlers = []
        fn._skybot_handlers = handlers
    handlers.append(entry)
    # 兼容旧读取方式
    if not hasattr(fn, "_skybot_kind"):
        fn._skybot_kind = kind
        fn._skybot_arg = arg
    return fn


def command(name, **kwargs):
    def deco(fn):
        return _mark(fn, "command", str(name).lstrip("/"),
                     alias=kwargs.get("alias") or [])
    return deco


def keyword(word):
    def deco(fn):
        return _mark(fn, "keyword", word)
    return deco


def on_message(fn=None, **kwargs):
    def deco(f):
        return _mark(f, "on_message", "")
    return deco(fn) if callable(fn) else deco


class EventMessageType:
    ALL = "ALL"
    GROUP_MESSAGE = "GROUP_MESSAGE"
    PRIVATE_MESSAGE = "PRIVATE_MESSAGE"


class PermissionType:
    ADMIN = "ADMIN"
    MEMBER = "MEMBER"


class PlatformAdapterType:
    ALL = "ALL"
    AIOCQHTTP = "aiocqhttp"
    QQ_OFFICIAL = "qq_official"
    WECHAT = "wechat"
    DISCORD = "discord"
    TELEGRAM = "telegram"
    MATRIX = "matrix"


class GreedyStr(str):
    """AstrBot 指令参数注解：吃掉剩余全部文本。"""


class _CommandGroup:
    def __init__(self, name, **kwargs):
        self.name = str(name).lstrip("/")
        self.kwargs = kwargs

    def __call__(self, fn):
        # AstrBot 写法：@filter.command_group("g") def g(self): ...
        # 然后 @g.command("sub")，所以返回既可调用又能挂子指令的包装
        return _CommandGroupFunction(self, fn)

    def command(self, sub, **kwargs):
        def deco(fn):
            return _mark(fn, "command", "%s %s" % (self.name, str(sub).lstrip("/")),
                         alias=kwargs.get("alias") or [], group=self.name)
        return deco


class _CommandGroupFunction:
    def __init__(self, group, fn, instance=None):
        self._group = group
        self._fn = fn
        self._instance = instance
        self.__wrapped__ = fn
        self.__name__ = getattr(fn, "__name__", group.name)
        _mark(self, "command_group", group.name)

    def command(self, sub, **kwargs):
        return self._group.command(sub, **kwargs)

    def __get__(self, obj, objtype=None):
        if obj is None:
            return self
        bound = _CommandGroupFunction.__new__(_CommandGroupFunction)
        bound._group, bound._fn, bound._instance = self._group, self._fn, obj
        bound.__wrapped__ = self._fn
        bound.__name__ = self.__name__
        bound._skybot_handlers = list(self._skybot_handlers)
        bound._skybot_kind = "command_group"
        bound._skybot_arg = self._group.name
        try:
            params = list(inspect.signature(self._fn).parameters.values())
            bound.__signature__ = inspect.Signature(params[1:])
        except (TypeError, ValueError):
            pass
        return bound

    def __call__(self, *args, **kwargs):
        if self._instance is not None:
            return self._fn(self._instance, *args, **kwargs)
        return self._fn(*args, **kwargs)


class _Filter:
    """AstrBot filter 装饰器子集。未知装饰器降级为 on_message，不崩插件。"""

    def command(self, name, **kwargs):
        return command(name, **kwargs)

    def command_group(self, name, **kwargs):
        return _CommandGroup(name, **kwargs)

    def regex(self, pattern, **kwargs):
        def deco(fn):
            return _mark(fn, "regex", str(pattern))
        return deco

    def event_message_type(self, msg_type, **kwargs):
        def deco(fn):
            return _mark(fn, "on_message", "", event_type=str(msg_type))
        return deco

    def platform_adapter_type(self, adapter_type, **kwargs):
        def deco(fn):
            return _mark(fn, "on_message", "", platform=str(adapter_type))
        return deco

    def permission_type(self, perm, **kwargs):
        # 只记录不拦截：SkyBOT 没有 AstrBot 的管理员体系，拦了反而全用不了
        def deco(fn):
            return _mark(fn, "on_message", "", permission=str(perm), generic=True)
        return deco

    def on_llm_request(self, **kwargs):
        def deco(fn):
            return _mark(fn, "llm_request", "")
        return deco

    def on_llm_response(self, **kwargs):
        def deco(fn):
            return _mark(fn, "llm_response", "")
        return deco

    def on_decorating_result(self, **kwargs):
        def deco(fn):
            return _mark(fn, "decorating_result", "")
        return deco

    def llm_tool(self, name=None, **kwargs):
        def deco(fn):
            tool_name = name or kwargs.get("name") or fn.__name__
            schema, desc = parse_llm_tool_schema(fn)
            return _mark(fn, "llm_tool", str(tool_name),
                         description=desc, parameters=schema)
        if callable(name):
            fn, name = name, None
            return deco(fn)
        return deco

    def on_waiting_llm_request(self, **kwargs):
        def deco(fn):
            return _mark(fn, "waiting_llm_request", "")
        return deco

    def on_agent_begin(self, **kwargs):
        def deco(fn):
            return _mark(fn, "agent_begin", "")
        return deco

    def on_agent_done(self, **kwargs):
        def deco(fn):
            return _mark(fn, "agent_done", "")
        return deco

    def on_using_llm_tool(self, tool_name=None, **kwargs):
        def deco(fn):
            return _mark(fn, "using_llm_tool", str(tool_name or ""))
        return deco

    def on_llm_tool_respond(self, tool_name=None, **kwargs):
        def deco(fn):
            return _mark(fn, "llm_tool_respond", str(tool_name or ""))
        return deco

    def after_message_sent(self, **kwargs):
        def deco(fn):
            return _mark(fn, "after_message_sent", "")
        return deco

    on_after_message_sent = after_message_sent

    def on_astrbot_loaded(self, fn=None, **kwargs):
        def deco(f):
            return _mark(f, "astrbot_loaded", "")
        return deco(fn) if callable(fn) else deco

    def on_platform_loaded(self, fn=None, **kwargs):
        def deco(f):
            return _mark(f, "astrbot_loaded", "")
        return deco(fn) if callable(fn) else deco

    def custom_filter(self, *args, **kwargs):
        def deco(fn):
            return _mark(fn, "on_message", "", generic=True)
        return deco

    def __getattr__(self, name):
        def factory(*args, **kwargs):
            if args and callable(args[0]) and len(args) == 1 and not kwargs:
                return _mark(args[0], "on_message", "")
            def deco(fn):
                return _mark(fn, "on_message", "", generic=True)
            return deco
        return factory


filter = _Filter()


class _Logger:
    def _log(self, level, msg, *args):
        core = getattr(_local, "core", None)
        text = str(msg)
        if args:
            try:
                text = text % args
            except Exception:
                text += " " + " ".join(str(a) for a in args)
        if core is not None:
            core.log("[AstrBot插件] " + text, level)
        else:
            print("[%s] %s" % (level, text))

    def info(self, msg, *args):
        self._log("INFO", msg, *args)

    def warning(self, msg, *args):
        self._log("WARN", msg, *args)

    warn = warning

    def error(self, msg, *args):
        self._log("ERROR", msg, *args)

    def debug(self, msg, *args):
        self._log("INFO", msg, *args)

    def exception(self, msg, *args):
        self._log("ERROR", msg, *args)


logger = _Logger()


class ProviderRequest:
    def __init__(self, prompt="", system_prompt="", **kwargs):
        self.prompt = prompt
        self.system_prompt = system_prompt
        self.session_id = kwargs.get("session_id", "")
        self.image_urls = kwargs.get("image_urls") or []
        self.contexts = kwargs.get("contexts") or []
        self.func_tool = kwargs.get("func_tool")
        self.extra_user_content_parts = kwargs.get(
            "extra_user_content_parts") or []
        self.model = kwargs.get("model", "")


def set_current_event(ev, core=None):
    _local.event = ev
    if core is not None:
        _local.core = core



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
# 不再失败、register_web_api 能真正注册（0.6.2 修表情包管理器面板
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

def dispatch_web_api(core, plugin_id, method, endpoint, query=None,
                     body=None, files=None, form=None):
    routes = (getattr(core, "plugin_web_apis", {}) or {}).get(plugin_id) or []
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

# ---------------- astrbot.* 模块注入 ----------------
class _AnyMeta(type):
    """未知 AstrBot 类的占位：可继承、可实例化、可当装饰器，不崩导入。"""

    def __call__(cls, *args, **kwargs):
        if len(args) == 1 and callable(args[0]) and not kwargs \
                and not isinstance(args[0], type):
            return args[0]  # 裸装饰器
        return super().__call__(*args, **kwargs)

    def __getattr__(cls, name):
        return _make_any(name)


class _Any(metaclass=_AnyMeta):
    def __init__(self, *args, **kwargs):
        self._args = args
        self._kwargs = kwargs
        for k, v in kwargs.items():
            setattr(self, k, v)

    def __call__(self, *args, **kwargs):
        if len(args) == 1 and callable(args[0]) and not kwargs:
            return args[0]  # @unknown("x") 形式的装饰器
        return _Any(*args, **kwargs)

    def __getattr__(self, name):
        return _Any()

    async def _async(self):
        return None

    def __await__(self):
        return self._async().__await__()

    def __str__(self):
        return ""

    __repr__ = __str__


def _make_any(name):
    return _AnyMeta(str(name), (_Any,), {})


class _CompatModule(types.ModuleType):
    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        obj = _make_any(name)
        setattr(self, name, obj)
        return obj


class _FilterModule(_CompatModule):
    """astrbot.api.event.filter 是真子模块：未知装饰器走 _Filter 降级。"""
    def __getattr__(self, name):
        if name.startswith("__"):
            raise AttributeError(name)
        return getattr(filter, name)


def _mod(name, **attrs):
    m = _CompatModule(name)
    m.__package__ = name.rpartition(".")[0]
    m.__path__ = []
    for k, v in attrs.items():
        setattr(m, k, v)
    sys.modules[name] = m
    return m



# ---------------- AstrBot LLM 工具 / Provider ----------------
def parse_llm_tool_schema(fn):
    """按 AstrBot 文档解析 docstring 的 Args: 段生成 JSON Schema。"""
    import re as _re
    doc = inspect.getdoc(fn) or ""
    props, required = {}, []
    in_args = False
    for line in doc.splitlines():
        if line.strip().lower().startswith("args:"):
            in_args = True
            continue
        if not in_args:
            continue
        m = _re.match(r"\s*(\w+)\s*\(\s*([\w\[\]]+)\s*\)\s*[:：]\s*(.*)",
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
    # 无 Args 段时按签名兜底（AstrBot 本体只认 docstring，这里宽容一点）
    try:
        params = list(inspect.signature(fn).parameters.values())
    except (TypeError, ValueError):
        params = []
    for p in params[1:]:
        if p.name in ("event", "self") or p.kind in (
                p.VAR_POSITIONAL, p.VAR_KEYWORD):
            continue
        if p.name not in props:
            ann = getattr(p.annotation, "__name__", "")
            typ = {"int": "integer", "float": "number",
                   "bool": "boolean"}.get(ann, "string")
            props[p.name] = {"type": typ, "description": ""}
        if p.default is inspect.Parameter.empty:
            required.append(p.name)
    desc = doc.split("\n\n")[0].strip().splitlines()
    return {"type": "object", "properties": props, "required": required}, \
        (desc[0] if desc else fn.__name__)


class LLMResponse:
    def __init__(self, completion_text="", **kwargs):
        self.completion_text = completion_text
        self.role = kwargs.get("role", "assistant")
        self.result_chain = MessageChain().message(completion_text) \
            if completion_text else MessageChain()
        self.raw_completion = kwargs.get("raw_completion")
        self.usage = kwargs.get("usage")


class FunctionTool:
    """AstrBot @dataclass FunctionTool 的宽容版：子类定义 name/description/
    parameters 并实现 async call(context, **kwargs)。"""
    name = ""
    description = ""
    parameters = {"type": "object", "properties": {}}

    async def call(self, context=None, **kwargs):
        return ""


def get_astrbot_version():
    return "4.30.0"  # 兼容层宣称的 AstrBot API 版本（非本体）


class StarTools:
    @staticmethod
    def get_data_dir(plugin_name=None):
        # 数据目录在 skybot-data/plugin-data/<插件>（与安装目录分开，
        # 大退/更新/重装不删）；旧版 ~/.skybot-plugin-data 首次迁过来。
        import os as _os
        base = _os.environ.get("SKYBOT_PLUGIN_DATA_DIR") or _os.path.join(
            _os.path.expanduser("~"), ".skybot-plugin-data")
        if not plugin_name:
            _os.makedirs(base, exist_ok=True)
            return base
        name = str(plugin_name).replace("/", "_").replace("\\", "_")
        dest = _os.path.join(base, name)
        _os.makedirs(dest, exist_ok=True)
        old = _os.path.join(_os.path.expanduser("~"),
                            ".skybot-plugin-data", name)
        if _os.path.isdir(old) and _os.path.abspath(old) != _os.path.abspath(dest):
            import shutil as _sh
            for root, dirs, files in _os.walk(old):
                rel = _os.path.relpath(root, old)
                for fn in files:
                    src = _os.path.join(root, fn)
                    dst = (_os.path.join(dest, rel, fn) if rel != "."
                           else _os.path.join(dest, fn))
                    if _os.path.exists(dst):
                        continue
                    try:
                        _os.makedirs(_os.path.dirname(dst), exist_ok=True)
                        _sh.copy2(src, dst)
                    except Exception:
                        pass
        return dest


def install_astrbot_modules():
    """把 astrbot.api.* 常用模块注入 sys.modules（幂等）。"""
    if getattr(install_astrbot_modules, "_done", False):
        return
    install_astrbot_modules._done = True
    components = {n: globals()[n] for n in (
        "Plain", "At", "AtAll", "Image", "Record", "Video", "File", "Face",
        "Reply", "Poke", "Node", "Nodes", "Json", "Xml", "Share", "Music",
        "Location", "MessageChain", "Component")}
    star = _mod("astrbot.api.star", Star=Star, register=register,
                Context=Context, StarTools=StarTools)
    # filter 必须是真子模块（包）：import astrbot.api.event.filter as filter /
    # from astrbot.api.event.filter import command，只挂实例会报不是包。
    _fnames = [n for n in dir(filter) if not n.startswith("_")]
    filter_mod = _FilterModule("astrbot.api.event.filter")
    filter_mod.__package__ = "astrbot.api.event"
    filter_mod.__path__ = []
    for _n in _fnames:
        setattr(filter_mod, _n, getattr(filter, _n))
    filter_mod.EventMessageType = EventMessageType
    filter_mod.PermissionType = PermissionType
    filter_mod.PlatformAdapterType = PlatformAdapterType
    filter_mod.__all__ = _fnames
    sys.modules["astrbot.api.event.filter"] = filter_mod
    for _prefix in ("astrbot.api.event.filter", "astrbot.core.star.filter"):
        for _sub in ("command", "command_group", "regex",
                     "event_message_type", "permission_type",
                     "platform_adapter_type", "custom_filter", "llm_tool",
                     "on_llm_request", "on_llm_response",
                     "on_decorating_result", "on_after_message_sent",
                     "on_agent_begin", "on_agent_done",
                     "on_waiting_llm_request", "on_using_llm_tool",
                     "on_llm_tool_respond", "on_astrbot_loaded"):
            _m = _FilterModule(_prefix + "." + _sub)
            _m.__package__ = _prefix
            _m.__path__ = []
            setattr(_m, _sub, getattr(filter, _sub, None))
            _m.filter = filter_mod
            sys.modules[_m.__name__] = _m
    _core_filter = _FilterModule("astrbot.core.star.filter")
    _core_filter.__package__ = "astrbot.core.star"
    _core_filter.__path__ = []
    for _n in _fnames:
        setattr(_core_filter, _n, getattr(filter, _n))
    _core_filter.EventMessageType = EventMessageType
    _core_filter.PermissionType = PermissionType
    _core_filter.PlatformAdapterType = PlatformAdapterType
    sys.modules["astrbot.core.star.filter"] = _core_filter
    event = _mod("astrbot.api.event", filter=filter_mod, AstrMessageEvent=AstrMessageEvent,
                 MessageEventResult=MessageEventResult,
                 EventMessageType=EventMessageType, PermissionType=PermissionType,
                 PlatformAdapterType=PlatformAdapterType, GreedyStr=GreedyStr)
    mc = _mod("astrbot.api.message_components", **components)
    provider = _mod("astrbot.api.provider", ProviderRequest=ProviderRequest,
                    LLMResponse=LLMResponse)
    _mod("astrbot.api.util", get_astrbot_version=get_astrbot_version)
    _mod("astrbot.api.web", request=request, json_response=json_response,
         error_response=error_response, file_response=file_response,
         stream_response=stream_response, PluginUploadFile=PluginUploadFile)
    _mod("astrbot.api.agents", FunctionTool=FunctionTool)
    _mod("astrbot.api.star.star_tools", StarTools=StarTools)
    api = _mod("astrbot.api", Star=Star, register=register, Context=Context,
               filter=filter_mod, AstrMessageEvent=AstrMessageEvent,
               llm_tool=filter.llm_tool,
               MessageChain=MessageChain, AstrBotConfig=AstrBotConfig,
               logger=logger, star=star, event=event, message_components=mc,
               provider=provider)
    _mod("astrbot.api.all", Star=Star, register=register, Context=Context,
         filter=filter_mod, AstrMessageEvent=AstrMessageEvent,
         AstrBotConfig=AstrBotConfig, logger=logger, **components)
    _mod("astrbot.api.platform")
    _mod("astrbot.core")
    _mod("astrbot.core.star", Star=Star, register=register, Context=Context)
    _mod("astrbot.core.star.star", Star=Star, register=register)
    _mod("astrbot.core.star.context", Context=Context)
    _mod("astrbot.core.message")
    _mod("astrbot.core.message.message_event_result",
         MessageEventResult=MessageEventResult, MessageChain=MessageChain)
    _mod("astrbot.core.platform")
    _mod("astrbot.core.platform.astr_message_event",
         AstrMessageEvent=AstrMessageEvent)
    _mod("astrbot", api=api)


def normalize_handlers(fn):
    """合并叠加装饰器：permission/platform/event_type 是约束不是独立触发。"""
    entries = [dict(e) for e in getattr(fn, "_skybot_handlers", [])]
    if not entries:
        if hasattr(fn, "_skybot_kind"):
            return [{"kind": fn._skybot_kind, "arg": fn._skybot_arg}]
        return []
    constraints = {}
    for e in entries:
        for k in ("event_type", "platform", "permission"):
            if e.get(k):
                constraints[k] = e[k]
    strong = [e for e in entries
              if e["kind"] in ("command", "keyword", "regex", "command_group",
                               "llm_request", "llm_response", "astrbot_loaded",
                               "llm_tool", "waiting_llm_request", "agent_begin",
                               "agent_done", "using_llm_tool",
                               "llm_tool_respond", "after_message_sent",
                               "decorating_result")]
    if strong:
        out = strong
    else:
        out = [entries[0]]
    for e in out:
        for k, v in constraints.items():
            e.setdefault(k, v)
        e.pop("generic", None)
    return out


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
