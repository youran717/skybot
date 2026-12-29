from astrbot.api.event import filter, AstrMessageEvent, EventMessageType
from astrbot.api.star import Context, Star, register
from astrbot.api import logger
import astrbot.api.message_components as Comp

@register("astrbot_plugin_hello", "tester", "示例", "1.2.0")
class Main(Star):
    def __init__(self, context: Context, config):
        super().__init__(context)
        self.config = config

    @filter.command("ahello", alias={"你好呀"})
    async def ahello(self, event: AstrMessageEvent, name: str = "朋友"):
        logger.info("ahello %s", name)
        yield event.plain_result(f"{self.config.get('greeting','你好')}，{name}！发送者 {event.get_sender_id()}")

    @filter.command("acount")
    async def acount(self, event: AstrMessageEvent, n: int = 1):
        total = int(self.config.get("count", 0)) + n
        self.config["count"] = total
        self.config.save_config()
        yield event.chain_result([Comp.Plain(f"计数 {total}")])

    @filter.regex(r"^ping$")
    async def ping(self, event: AstrMessageEvent):
        yield event.plain_result("pong")

    @filter.command("grouponly")
    async def grp(self, event: AstrMessageEvent):
        yield event.plain_result("在群里!" if event.is_group() else "不在群里")
