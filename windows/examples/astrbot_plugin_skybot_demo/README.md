# SkyBOT AstrBot 示例插件

AstrBot 格式插件在 SkyBOT Windows 版的兼容示例：

- `metadata.yaml`：插件元数据 + `views` 声明扩展面板
- `main.py`：`@filter.command("skybotdemo")` 指令，async generator yield 回复
- `_conf_schema.json`：配置表单（string/int/options/bool/list/object）
- `pages/dashboard/index.html`：扩展面板，bridge 读写配置
- `requirements.txt`：依赖声明（导入时自动 pip 装）

用法：SkyBOT 插件页「从文件安装」选打包好的 zip，或把本目录推到
GitHub 后「填链接导入」填仓库地址。装好后发 `/skybotdemo`，
卡片上会出现「扩展面板」和「配置」按钮。
