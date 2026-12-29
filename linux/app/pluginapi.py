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
        ev = getattr(_local, "event", None)
        if ev is not None:
            for t in result_to_texts(chain):
                ev._replies.append(t)
            return True
        return False

    async def llm_generate(self, chat_provider_id=None, prompt="", **kwargs):
        text = self.ai(prompt) if prompt else ""
        return types.SimpleNamespace(completion_text=text, role="assistant",
                                     result_chain=MessageChain().message(text))

    def get_using_provider(self, umo=None):
        return None

    def get_all_providers(self):
        return []

    def get_platform(self, platform_id=None):
        return None

    def get_all_platforms(self):
        return []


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


def set_current_event(ev, core=None):
    _local.event = ev
    if core is not None:
        _local.core = core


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


def install_astrbot_modules():
    """把 astrbot.api.* 常用模块注入 sys.modules（幂等）。"""
    if getattr(install_astrbot_modules, "_done", False):
        return
    install_astrbot_modules._done = True
    components = {n: globals()[n] for n in (
        "Plain", "At", "AtAll", "Image", "Record", "Video", "File", "Face",
        "Reply", "Poke", "Node", "Nodes", "Json", "Xml", "Share", "Music",
        "Location", "MessageChain", "Component")}
    star = _mod("astrbot.api.star", Star=Star, register=register, Context=Context)
    event = _mod("astrbot.api.event", filter=filter, AstrMessageEvent=AstrMessageEvent,
                 MessageEventResult=MessageEventResult,
                 EventMessageType=EventMessageType, PermissionType=PermissionType,
                 PlatformAdapterType=PlatformAdapterType, GreedyStr=GreedyStr)
    mc = _mod("astrbot.api.message_components", **components)
    provider = _mod("astrbot.api.provider", ProviderRequest=ProviderRequest)
    api = _mod("astrbot.api", Star=Star, register=register, Context=Context,
               filter=filter, AstrMessageEvent=AstrMessageEvent,
               MessageChain=MessageChain, AstrBotConfig=AstrBotConfig,
               logger=logger, star=star, event=event, message_components=mc,
               provider=provider)
    _mod("astrbot.api.all", Star=Star, register=register, Context=Context,
         filter=filter, AstrMessageEvent=AstrMessageEvent,
         AstrBotConfig=AstrBotConfig, logger=logger, **components)
    _mod("astrbot.api.platform")
    _mod("astrbot.api.util")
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
                               "llm_request", "llm_response", "astrbot_loaded")]
    if strong:
        out = strong
    else:
        out = [entries[0]]
    for e in out:
        for k, v in constraints.items():
            e.setdefault(k, v)
        e.pop("generic", None)
    return out
