from skybot import Star, command, keyword


class Main(Star):
    @command("hello")
    async def hello(self, event):
        self.context.log("hello 指令被触发")
        count = int(self.context.config("count", "0")) + 1
        self.context.set_config("count", str(count))
        yield event.plain_result(f"你好，我是 Python 插件！这是第 {count} 次打招呼。")

    @keyword("你好")
    def greet(self, event):
        return "你好呀（来自 Python 插件）"
