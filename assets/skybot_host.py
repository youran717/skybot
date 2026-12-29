# SkyBOT Python 插件宿主：由 App 以独立进程启动，stdin/stdout 一行一个 JSON。
# 插件作者不用看这个文件，写法见 docs/python-plugin.md。
import asyncio
import importlib.util
import inspect
import json
import os
import sys
import traceback
import types

# ---------------- 给插件用的 skybot 模块 ----------------
skybot = types.ModuleType("skybot")


class Star:
    """AstrBot 风格插件基类：class Main(Star): 并用 @command/@keyword/@on_message。"""
    context = None

    def __init__(self, context=None):
        self.context = context


def _decorator(kind, arg):
    def wrap(fn):
        fn._skybot_kind = kind
        fn._skybot_arg = arg
        return fn
    return wrap


def command(name):
    """注册指令：用户发 /name 或 name 开头时触发。"""
    return _decorator("command", name.lstrip("/"))


def keyword(word):
    """注册关键词：消息包含 word 时触发。"""
    return _decorator("keyword", word)


def on_message(fn=None):
    """注册消息处理器：每条消息都调用，返回文本或 None。"""
    if fn is None:
        return _decorator("message", "")
    return _decorator("message", "")(fn)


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


skybot.Star = Star
skybot.command = command
skybot.keyword = keyword
skybot.on_message = on_message
skybot.register = _Register
sys.modules["skybot"] = skybot


class Event:
    """一条消息事件。plain_result(文本) 生成回复；stop_event() 阻止后续处理。"""

    def __init__(self, raw):
        self.platform = raw.get("platform", "")
        self.chat_type = raw.get("chatType", "")
        self.sender_id = raw.get("senderId", "")
        self.group_id = raw.get("groupId", 0)
        self.text = raw.get("text", "")
        self.message_str = self.text
        self.bot_id = raw.get("botId", "")
        self.bot_name = raw.get("botName", "")
        self.timestamp_ms = raw.get("timestampMs", 0)
        self._stopped = False

    def is_group(self):
        return self.chat_type == "group"

    def is_private(self):
        return self.chat_type != "group"

    def plain_result(self, text):
        return str(text)

    def stop_event(self):
        self._stopped = True


class Context:
    """插件上下文：日志、自身配置、调 AI、主动回复当前消息。"""

    def __init__(self, host, plugin_id, config):
        self._host = host
        self.plugin_id = plugin_id
        self._config = dict(config or {})

    def log(self, message):
        self._host.send({"type": "log", "plugin": self.plugin_id,
                         "text": str(message)})

    def config(self, key, default=""):
        return self._config.get(key, default)

    def set_config(self, key, value):
        self._config[key] = str(value)
        self._host.send({"type": "config_set", "plugin": self.plugin_id,
                         "key": str(key), "value": str(value)})

    def ai(self, prompt):
        """调当前机器人配置文件里的对话模型，返回回复文本（失败抛异常）。"""
        return self._host.ai_request(self.plugin_id, str(prompt))

    def reply(self, text):
        self._host.pending_replies.append(str(text))


class Plugin:
    def __init__(self, pid, handlers):
        self.id = pid
        self.handlers = handlers  # list of (kind, arg, fn, ctx)


class Host:
    def __init__(self):
        self.plugins = []
        self.pending_replies = []
        self._ai_seq = 0
        self._inbox = []  # ai() 等待期间收到的其他消息先排队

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
        errors = {}
        for spec in specs:
            pid = spec.get("id", "")
            try:
                handlers = self._load_one(spec)
                self.plugins.append(Plugin(pid, handlers))
            except BaseException:
                errors[pid] = traceback.format_exc(limit=3).strip().splitlines()[-1]
        self.send({"type": "ready",
                   "loaded": [p.id for p in self.plugins],
                   "errors": errors})

    def _load_one(self, spec):
        pid = spec["id"]
        pdir = spec["dir"]
        entry = spec.get("entry") or "main.py"
        path = os.path.join(pdir, entry)
        if not os.path.isfile(path):
            raise FileNotFoundError("插件包里没有 " + entry)
        ctx = Context(self, pid, spec.get("config"))
        mod_name = "skybot_plugin_" + pid.replace("-", "_")
        if pdir not in sys.path:
            sys.path.insert(0, pdir)
        module_spec = importlib.util.spec_from_file_location(mod_name, path)
        module = importlib.util.module_from_spec(module_spec)
        sys.modules[mod_name] = module
        module_spec.loader.exec_module(module)

        handlers = []

        def collect(obj, bound_self=None):
            for name in dir(obj):
                if name.startswith("__"):
                    continue
                try:
                    fn = getattr(obj, name)
                except BaseException:
                    continue
                kind = getattr(fn, "_skybot_kind", None)
                if kind and callable(fn):
                    handlers.append((kind, getattr(fn, "_skybot_arg", ""), fn, ctx))

        # Star 子类（AstrBot 风格）
        for name in dir(module):
            obj = getattr(module, name)
            if inspect.isclass(obj) and issubclass(obj, Star) and obj is not Star:
                try:
                    instance = obj(ctx)
                except TypeError:
                    instance = obj()
                    instance.context = ctx
                collect(instance)
        # 模块级装饰器函数 + 简单写法 on_message(event, ctx)
        collect(module)
        fn = getattr(module, "on_message", None)
        if callable(fn) and not getattr(fn, "_skybot_kind", None):
            handlers.append(("message", "", fn, ctx))
        if not handlers:
            raise RuntimeError("插件没有注册任何处理器（用 @command/@keyword/@on_message）")
        return handlers

    # ---------------- 消息分发 ----------------
    def handle_message(self, msg):
        event = Event(msg.get("event") or {})
        replies = []
        handled_by = ""
        text = event.text.strip()
        for plugin in self.plugins:
            self.pending_replies = []
            try:
                for kind, arg, fn, ctx in plugin.handlers:
                    if kind == "command":
                        t = text[1:] if text.startswith("/") else text
                        if not (t == arg or t.startswith(arg + " ")
                                or t.startswith(arg + "　")):
                            continue
                    elif kind == "keyword":
                        if arg not in text:
                            continue
                    result = self._call(fn, event, ctx)
                    replies.extend(self._flatten(result))
                    replies.extend(self.pending_replies)
                    self.pending_replies = []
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
        self.send({"type": "result", "id": msg.get("id"),
                   "plugin": handled_by,
                   "replies": [r for r in replies if r and r.strip()]})

    def _call(self, fn, event, ctx):
        params = [p for p in inspect.signature(fn).parameters.values()
                  if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]
        # 绑定方法不含 self；模块函数 on_message(event, ctx) 两个参数
        if len(params) >= 2:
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
        if isinstance(result, (list, tuple)):
            out = []
            for item in result:
                out.extend(self._flatten(item))
            return out
        return [str(result)]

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
