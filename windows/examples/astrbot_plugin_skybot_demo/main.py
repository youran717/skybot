# -*- coding: utf-8 -*-
"""AstrBot 插件示例，可直接在 SkyBOT Windows 版里填链接/文件导入运行。"""
from astrbot.api.event import AstrMessageEvent, filter
from astrbot.api.star import Context, Star, register


@register("astrbot_plugin_skybot_demo", "SkyBOT",
          "AstrBot 插件兼容示例", "1.0.0")
class SkybotDemoPlugin(Star):
    def __init__(self, context: Context, config=None):
        super().__init__(context)
        self.config = config

    @filter.command("skybotdemo", alias=["演示插件"])
    async def demo(self, event: AstrMessageEvent, repeat: int = 0):
        """发 /skybotdemo 或 /skybotdemo 3 试试。"""
        cfg = self.config or {}
        greeting = cfg.get("greeting") or "你好"
        times = repeat or int(cfg.get("repeat") or 1)
        times = max(1, min(times, 5))
        count = int(cfg.get("count") or 0) + 1
        if self.config is not None:
            self.config["count"] = count
            self.config.save_config()
        yield event.plain_result(
            "%s，%s！这是第 %d 次演示。%s" % (
                greeting, event.get_sender_name(), count,
                " ".join(["演示"] * times)))

    @filter.command("demoecho")
    async def echo(self, event: AstrMessageEvent, text: str = ""):
        yield event.plain_result("你说的是：" + (text or "（空）"))
