# -*- coding: utf-8 -*-
"""插件 API：插件里 `from skybot import Star, command, keyword, on_message`。

与安卓版 docs/python-plugin.md 一致。主程序把本模块注册为 sys.modules['skybot']。
"""
import threading

_local = threading.local()


class _Result:
    def __init__(self, text):
        self.text = text


class Event:
    def __init__(self, msg, bot):
        self.text = msg.get("text", "")
        self.message_str = self.text
        self.platform = msg.get("platform", "")
        self.chat_type = "group" if msg.get("group") else "private"
        self.sender_id = msg.get("user_id", "")
        self.group_id = msg.get("chat_id", "") if msg.get("group") else 0
        self.bot_id = bot.id
        self.bot_name = bot.name
        self._stopped = False
        self._replies = []

    def is_group(self):
        return self.chat_type == "group"

    def is_private(self):
        return self.chat_type == "private"

    def plain_result(self, text):
        return _Result(str(text))

    def stop_event(self):
        self._stopped = True


class Context:
    """每个插件一份。ctx.log / config / set_config / ai / reply。"""

    def __init__(self, core, plugin_id, permissions):
        self._core = core
        self.plugin_id = plugin_id
        self._perms = permissions or []

    def _need(self, perm):
        return perm in self._perms

    def log(self, text):
        if self._need("log"):
            self._core.log("[插件:%s] %s" % (self.plugin_id, text))

    def config(self, key, default=None):
        if not self._need("config"):
            return default
        return self._core.plugin_config_get(self.plugin_id, key, default)

    def set_config(self, key, value):
        if self._need("config"):
            self._core.plugin_config_set(self.plugin_id, key, value)

    def ai(self, prompt):
        if not self._need("ai"):
            return ""
        return self._core.ai_oneshot(str(prompt))

    def reply(self, text):
        ev = getattr(_local, "event", None)
        if ev is not None and self._need("message.reply"):
            ev._replies.append(str(text))


class Star:
    context = None  # 主程序注入


def command(name):
    def deco(fn):
        fn._skybot_kind = "command"
        fn._skybot_arg = name.lstrip("/")
        return fn
    return deco


def keyword(word):
    def deco(fn):
        fn._skybot_kind = "keyword"
        fn._skybot_arg = word
        return fn
    return deco


def on_message(fn):
    fn._skybot_kind = "on_message"
    fn._skybot_arg = ""
    return fn


def set_current_event(ev):
    _local.event = ev
