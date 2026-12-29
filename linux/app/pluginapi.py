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
        registry.setdefault(self.plugin_id, []).append(
            (str(route), view_handler, list(methods or ["GET", "POST"]), desc))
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
        import os as _os
        base = _os.path.join(_os.path.expanduser("~"), ".skybot-plugin-data")
        if plugin_name:
            base = _os.path.join(base, str(plugin_name))
        _os.makedirs(base, exist_ok=True)
        return base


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
    event = _mod("astrbot.api.event", filter=filter, AstrMessageEvent=AstrMessageEvent,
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
               filter=filter, AstrMessageEvent=AstrMessageEvent,
               MessageChain=MessageChain, AstrBotConfig=AstrBotConfig,
               logger=logger, star=star, event=event, message_components=mc,
               provider=provider)
    _mod("astrbot.api.all", Star=Star, register=register, Context=Context,
         filter=filter, AstrMessageEvent=AstrMessageEvent,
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
