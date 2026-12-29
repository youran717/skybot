# Sky Bot 插件市场

插件市场双切换（0.5.1 起，安卓/Windows/Linux 同一口径，切换状态记住），
另有填链接与清单两种获取方式：

1. **SkyBOT 市场（GitHub topic）**：请求 GitHub 公开 API 搜索
   `topic:skybot-plugin` 的仓库（无需登录），列表显示名称、作者、简介、
   星标和更新时间；点安装走该仓库 Release 里的 `skybot-plugin-*.zip` 资产，
   没有 Release 资产时下仓库源码。网络失败中文报错可重试。
2. **AstrBot 市场（官方索引）**：默认拉 AstrBot 官方市场索引
   `https://cloud.astrbot.app/api/v1/market/plugins.json`（失败回退官方
   插件集合仓库 `AstrBotDevs/AstrBot_Plugins_Collection` 与 jsDelivr 镜像），
   列表显示名称（display_name）、作者、简介、版本和星标，可搜索；
   点安装走 AstrBot 插件导入（优先下市场给的 `download_url` zip，
   没有就下仓库源码，metadata.yaml 兼容层运行）。
   索引 URL 可配置：Windows/Linux 在系统设置「AstrBot 市场索引 URL」，
   安卓在市场页 AstrBot 市场下填，留空用官方源。
3. **手动填仓库链接**：填 `https://github.com/作者/仓库` 或 zip 直链安装，
   SkyBOT 与 AstrBot 插件都认。
4. **index.json 市场清单**（安卓）：填任意 HTTPS 的 `index.json` 地址刷新安装（见下）。

## 命名规范（市场检测靠这个）

- GitHub 仓库名：`skybot-plugin-xxxx`（全小写连字符，如 `skybot-plugin-weather`），
  并给仓库加 **Topic：`skybot-plugin`**。
- 插件包文件名：`skybot-plugin-xxxx-版本号.zip`（如 `skybot-plugin-weather-1.0.0.zip`），
  包内 `plugin.json` + `main.py`（Python 插件，解释器已内置）。
- `plugin.json` 的 `id`：`xxxx`（小写字母数字连字符，如 `weather`），
  `name` 写中文显示名；另含 version/author/description/entry/apiVersion/permissions/repo。
- 不符合规范时 App 中文提示，用户确认后仍可安装，不硬拦自用插件。

## index.json 格式

```json
{
  "name": "我的插件市场",
  "plugins": [
    {
      "id": "hello",
      "name": "示例插件",
      "version": "1.0.0",
      "author": "作者名",
      "description": "一句话说明",
      "entry": "main.py",
      "apiVersion": 1,
      "permissions": ["message.receive", "message.reply", "log", "config"],
      "repo": "https://github.com/your-name/skybot-plugin-hello",
      "download_url": "https://github.com/your-name/skybot-plugin-hello/releases/download/v1.0.0/skybot-plugin-hello-1.0.0.zip",
      "sha256": "插件包文件的 SHA256 十六进制小写"
    }
  ]
}
```

也接受顶层直接是数组 `[{...}, {...}]`。

## 字段说明

- 与 `plugin.json` 相同的字段（id/name/version/author/description/entry/apiVersion/permissions/repo）；
  实际安装时以插件包内 `plugin.json` 为准，市场条目用于列表展示和更新检查。
  条目命名不符合规范时 App 在列表里中文提示，仍可确认安装。
- `download_url`：插件包 HTTPS 直链（必填，非 HTTPS 会被拒绝）。
- `sha256`：强烈建议填写。填写后下载必须校验通过才允许安装，防包被篡改。
  计算：`sha256sum skybot-plugin-hello-1.0.0.zip`。

## 托管建议

- index.json 放在 GitHub 仓库里用 raw 链接，或 GitHub Pages，免费且自带 HTTPS。
- 市场维护者应只收录自己核对过来源的插件；Python 插件等于在本机运行代码，
  用户安装前 App 会显示来源、作者、版本、权限并要求确认。
