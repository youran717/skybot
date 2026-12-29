# -*- coding: utf-8 -*-
"""SkyBOT <-> AstrBot 配置导入导出。

AstrBot 真实格式（docs.astrbot.app/dev/astrbot-config.html，2026-12-29 核对）：
data/cmd_config.json 顶层含 config_version / platform_settings / provider /
provider_settings(default_provider_id, default_personality, wake_prefix,
max_context_length) / platform / persona(deprecated) / wake_prefix / admins_id /
http_proxy / timezone。AstrBot 4.10+ 把提供商拆成 provider_sources（端点+Key：
{id, provider, type: openai_chat_completion, provider_type, enable, key:[],
api_base}）和 provider（每模型一项：{id, provider_source_id, model,
modalities}）；旧版 provider 每项自带 key/api_base/model_config.model。
platform 每项 {id, type, enable, ...平台字段}，如 aiocqhttp 的
ws_reverse_host/ws_reverse_port/ws_reverse_token、qq_official 的 appid/secret、
discord 的 discord_token、telegram 的 telegram_token。
persona 每项 {name, prompt, begin_dialogs}。

导出默认脱敏（密钥写空字符串），include_secrets=True 才带真实密钥。
导入容错：cmd_config 整份 / 单个 abconf 配置文件 / SkyBOT 自己导出的文件 /
只有 provider_sources、platform、persona 等片段；同名改名不覆盖；
导入的机器人一律先禁用，避免和正在跑的 AstrBot 抢同一账号。
"""
import copy
import json
import re

MASKED_NOTE = "密钥已脱敏，导入后请在 SkyBOT 里重新填 Key/Token"
# 与 main.py 端口统一保持一致：控制台 7493，QQ 从 7493 起找空位（首个 7494）
CONSOLE_PORT = 7493
ASTRBOT_PORTS = (6185, 6199)
ONEBOT_PORT_BASE = 7493


def _allocate_onebot_port(used, console_port=CONSOLE_PORT):
    port = ONEBOT_PORT_BASE
    used = set(used or ())
    while port in used or port == console_port or port == CONSOLE_PORT \
            or port in ASTRBOT_PORTS:
        port += 1
    return port

# AstrBot platform type -> SkyBOT platform
PLATFORM_IN = {
    "aiocqhttp": "qq", "onebot": "qq", "onebot_v11": "qq", "qq": "qq",
    "qq_official": "qqofficial", "qqofficial": "qqofficial",
    "qq_official_webhook": "qqofficial",
    "discord": "discord", "telegram": "telegram", "matrix": "matrix",
    "weixin_oc": "wechat", "wechat": "wechat", "weixin": "wechat",
    "wechatpad": "wechat",
}
SECRET_FIELD_RE = re.compile(
    r"(key|token|secret|password|passwd|credential)", re.I)


def _s(v):
    return v.strip() if isinstance(v, str) else ""


def _first(d, *keys):
    for k in keys:
        v = d.get(k)
        if v not in (None, "", [], {}):
            return v
    return ""


def _key_list(v):
    if isinstance(v, list):
        return [str(x) for x in v if str(x).strip()]
    return [v] if _s(v) else []


def unique_name(name, taken):
    name = _s(name) or "未命名"
    if name not in taken:
        taken.add(name)
        return name, False
    cand = name + "（导入）"
    i = 2
    while cand in taken:
        cand = "%s（导入%d）" % (name, i)
        i += 1
    taken.add(cand)
    return cand, True


# ---------------------------------------------------------------- 导出
def export_astrbot(cfg, include_secrets=False):
    """SkyBOT config -> AstrBot cmd_config 兼容 dict。"""
    providers = cfg.get("providers") or []
    personas = cfg.get("personas") or []
    profiles = cfg.get("profiles") or []
    bots = cfg.get("bots") or []
    settings = cfg.get("settings") or {}

    sources, provider_entries = [], []
    default_provider_id = ""
    # 默认模型：第一个配置文件选的提供商/模型
    first_prof = profiles[0] if profiles else {}
    for p in providers:
        sid = _slug(p.get("name")) or p.get("id") or "provider"
        base_sid, n = sid, 2
        while any(s["id"] == sid for s in sources):
            sid = "%s-%d" % (base_sid, n)
            n += 1
        is_embed = p.get("type") == "embed"
        sources.append({
            "id": sid,
            "provider": "openai",
            "type": "openai_embedding" if is_embed else "openai_chat_completion",
            "provider_type": "embedding" if is_embed else "chat_completion",
            "enable": bool(p.get("enabled", True)),
            "key": [p.get("apiKey", "")] if (include_secrets and p.get("apiKey")) else [],
            "api_base": p.get("baseUrl", ""),
            "name": p.get("name", sid),
        })
        for model in (p.get("models") or []):
            entry_id = "%s/%s" % (sid, model)
            provider_entries.append({
                "id": entry_id,
                "provider_source_id": sid,
                "model": model,
                "model_config": {"model": model},
                "type": "openai_embedding" if is_embed else "openai_chat_completion",
                "provider_type": "embedding" if is_embed else "chat_completion",
                "enable": bool(p.get("enabled", True)),
                "key": [p.get("apiKey", "")] if (include_secrets and p.get("apiKey")) else [],
                "api_base": p.get("baseUrl", ""),
                "modalities": ["text"],
            })
            if (not default_provider_id and not is_embed
                    and p.get("id") == first_prof.get("providerId")
                    and model == first_prof.get("model")):
                default_provider_id = entry_id
    if not default_provider_id:
        chat = [e for e in provider_entries
                if e["provider_type"] == "chat_completion"]
        default_provider_id = chat[0]["id"] if chat else ""

    persona_entries = []
    for per in personas:
        dialogs = []
        for line in (_s(per.get("examples"))).splitlines():
            line = line.strip()
            if line.startswith(("用户：", "用户:")):
                dialogs.append(line[3:].strip())
            elif line.startswith(("助手：", "助手:")):
                dialogs.append(line[3:].strip())
        persona_entries.append({
            "name": per.get("name") or "default",
            "prompt": per.get("prompt", ""),
            "begin_dialogs": dialogs,
            "_skybot": {"opening": per.get("opening", ""),
                        "temperature": per.get("temperature", 0.7),
                        "examples": per.get("examples", "")},
        })
    default_persona = ""
    for per in personas:
        if per.get("id") == first_prof.get("personaId"):
            default_persona = per.get("name") or ""
    if not default_persona and personas:
        default_persona = personas[0].get("name") or "default"

    platform_entries = []
    for b in bots:
        platform_entries.append(_export_bot(b, include_secrets))

    wake = [w.strip() for w in re.split(r"[,，]", first_prof.get("wakeWords") or "")
            if w.strip()]
    admins = [a.strip() for a in re.split(r"[,，\s]+", first_prof.get("adminIds") or "")
              if a.strip()]
    out = {
        "config_version": 2,
        "platform_settings": {
            "unique_session": False,
            "rate_limit": {"time": 60, "count": 30, "strategy": "stall"},
            "reply_prefix": "",
            "forward_threshold": 1500,
            "enable_id_white_list": False,
            "id_whitelist": [],
            "segmented_reply": {"enable": False},
        },
        "provider_sources": sources,
        "provider": provider_entries,
        "provider_settings": {
            "enable": True,
            "default_provider_id": default_provider_id,
            "default_image_caption_provider_id": "",
            "provider_pool": ["*"],
            "wake_prefix": "",
            "default_personality": default_persona or "default",
            "persona_pool": ["*"],
            "prompt_prefix": "{{prompt}}",
            "max_context_length": int(first_prof.get("contextRounds") or 20),
            "streaming_response": False,
        },
        "provider_stt_settings": {"enable": False, "provider_id": ""},
        "provider_tts_settings": {"enable": False, "provider_id": "",
                                  "dual_output": False},
        "admins_id": admins or ["astrbot"],
        "http_proxy": settings.get("proxy", ""),
        "platform": platform_entries,
        "wake_prefix": wake or ["/"],
        "log_level": "INFO",
        "persona": persona_entries,
        "timezone": "Asia/Shanghai",
        "plugin_set": ["*"],
        # SkyBOT 自己的完整配置文件（AstrBot 会忽略未知键；导回 SkyBOT 时
        # 靠它精确恢复配置文件，密钥仍按上面的脱敏规则处理）
        "_skybot": {
            "exported_by": "SkyBOT Windows",
            "secrets_included": bool(include_secrets),
            "profiles": [_export_profile(p, cfg) for p in profiles],
            "bots_profile": {b.get("name", ""): _profile_name(cfg, b.get("profileId"))
                             for b in bots},
        },
    }
    if not include_secrets:
        out["_skybot"]["note"] = MASKED_NOTE
    return out


def _slug(name):
    s = re.sub(r"[^A-Za-z0-9_\-]+", "-", _s(name)).strip("-").lower()
    return s[:48]


def _profile_name(cfg, pid):
    for p in cfg.get("profiles") or []:
        if p.get("id") == pid:
            return p.get("name", "")
    return ""


def _export_profile(prof, cfg):
    prov_name = model = persona_name = ""
    for p in cfg.get("providers") or []:
        if p.get("id") == prof.get("providerId"):
            prov_name, model = p.get("name", ""), prof.get("model", "")
    for per in cfg.get("personas") or []:
        if per.get("id") == prof.get("personaId"):
            persona_name = per.get("name", "")
    keep = {k: copy.deepcopy(v) for k, v in prof.items()
            if k not in ("id", "providerId", "personaId",
                         "backupProviderId", "backupModel")}
    keep.update({"providerName": prov_name, "model": model,
                 "personaName": persona_name})
    return keep


def _secret(v, include):
    return v if (include and v) else ""


def _export_bot(bot, include_secrets):
    plat, c = bot.get("platform"), bot.get("cfg") or {}
    entry = {"id": bot.get("name") or plat, "enable": bool(bot.get("enabled"))}
    if plat == "qq":
        entry.update({
            "type": "aiocqhttp",
            "ws_reverse_host": "0.0.0.0",
            "ws_reverse_port": int(c.get("onebotPort") or _allocate_onebot_port(())),
            "ws_reverse_token": _secret(c.get("onebotToken", ""), include_secrets),
        })
        if _s(c.get("onebotForward")):
            entry["_skybot_onebot_forward"] = c["onebotForward"]
    elif plat == "qqofficial":
        entry.update({"type": "qq_official",
                      "appid": c.get("appId", ""),
                      "secret": _secret(c.get("appSecret", ""), include_secrets),
                      "sandbox": bool(c.get("sandbox"))})
    elif plat == "discord":
        entry.update({"type": "discord",
                      "discord_token": _secret(c.get("token", ""), include_secrets)})
    elif plat == "telegram":
        entry.update({"type": "telegram",
                      "telegram_token": _secret(c.get("token", ""), include_secrets)})
    elif plat == "matrix":
        entry.update({"type": "matrix",
                      "homeserver": c.get("homeserver", ""),
                      "access_token": _secret(c.get("token", ""), include_secrets),
                      "_skybot_note": "AstrBot 官方无 Matrix 适配器，此项供导回 SkyBOT"})
    elif plat == "wechat":
        entry.update({"type": "weixin_oc",
                      "_skybot_note": "微信扫码登录态不导出，导入后需重新扫码"})
    else:
        entry.update({"type": plat or "unknown"})
    return entry


# ---------------------------------------------------------------- 导入
def parse_import_text(text):
    if not isinstance(text, str) or not text.strip():
        raise ValueError("文件是空的，请选 AstrBot 的 cmd_config.json 或 SkyBOT 导出的 JSON")
    if len(text) > 5 * 1024 * 1024:
        raise ValueError("文件太大了（超过 5MB），这不像配置文件")
    cleaned = text.lstrip("\ufeff").strip()
    try:
        data = json.loads(cleaned)
    except Exception:
        # 容错：去掉整行 // 注释再试（AstrBot 文档示例是 jsonc）
        lines = [l for l in cleaned.splitlines()
                 if not l.strip().startswith("//")]
        try:
            data = json.loads("\n".join(lines))
        except Exception as e:
            raise ValueError("这不是有效的 JSON 配置文件（中文提示：请确认选的是 "
                             "cmd_config.json，文件没被截断）：%s" % e)
    if isinstance(data, list):
        data = {"persona": data}
    if not isinstance(data, dict):
        raise ValueError("配置文件格式不对：最外层应该是 JSON 对象")
    return data


def plan_import(data, cfg):
    """解析成导入计划（不改 cfg）。返回可预览的 dict，含内部 _items。"""
    warnings, renames = [], []
    taken = {
        "providers": {p.get("name") for p in cfg.get("providers") or []},
        "personas": {p.get("name") for p in cfg.get("personas") or []},
        "profiles": {p.get("name") for p in cfg.get("profiles") or []},
        "bots": {b.get("name") for b in cfg.get("bots") or []},
    }
    providers = _plan_providers(data, taken, warnings, renames)
    personas = _plan_personas(data, taken, warnings, renames)
    bots = _plan_bots(data, taken, warnings, renames)
    profiles = _plan_profiles(data, cfg, providers, personas, taken,
                              warnings, renames)
    if not (providers or personas or bots or profiles):
        raise ValueError("这个文件里没找到能导入的内容（中文提示：需要 AstrBot 的 "
                         "provider_sources / provider / platform / persona，"
                         "或 SkyBOT 自己导出的配置 JSON）")
    if bots:
        warnings.append("导入的机器人会先保持禁用，确认没和 AstrBot 抢同一账号后"
                        "再去机器人页手动启用")
    if any(not p["apiKey"] for p in providers):
        warnings.append("有提供商没带 API Key（可能导出时脱敏了），导入后请补填")
    summary = {
        "providers": [p["name"] for p in providers],
        "personas": [p["name"] for p in personas],
        "profiles": [p["name"] for p in profiles],
        "bots": ["%s（%s）" % (b["name"], b["platform"]) for b in bots],
        "counts": {"providers": len(providers), "personas": len(personas),
                   "profiles": len(profiles), "bots": len(bots)},
        "renames": renames,
        "warnings": warnings,
        "secretsPresent": bool(
            any(p["apiKey"] for p in providers)
            or any(any(SECRET_FIELD_RE.search(k) and v
                       for k, v in (b.get("cfg") or {}).items()) for b in bots)),
    }
    return {"summary": summary,
            "_items": {"providers": providers, "personas": personas,
                       "profiles": profiles, "bots": bots}}


def _plan_providers(data, taken, warnings, renames):
    out = []
    # SkyBOT 自己导出的原生结构也认
    for p in data.get("providers") or []:
        if isinstance(p, dict) and ("baseUrl" in p or "models" in p):
            name, renamed = unique_name(p.get("name"), taken["providers"])
            if renamed:
                renames.append("提供商「%s」已存在，改名为「%s」" % (p.get("name"), name))
            out.append({"name": name, "type": p.get("type") or "chat",
                        "baseUrl": p.get("baseUrl", ""),
                        "apiKey": p.get("apiKey", ""),
                        "models": list(p.get("models") or []),
                        "enabled": bool(p.get("enabled", True)),
                        "_src_id": p.get("id", ""), "_src_name": p.get("name", "")})
    sources = [s for s in (data.get("provider_sources") or [])
               if isinstance(s, dict)]
    entries = [e for e in (data.get("provider") or []) if isinstance(e, dict)]
    by_source = {}
    for e in entries:
        by_source.setdefault(e.get("provider_source_id") or "", []).append(e)
    seen_entry_ids = set()
    for src in sources:
        ptype = _provider_kind(src)
        if ptype is None:
            warnings.append("跳过不支持的提供商类型：%s（%s）"
                            % (src.get("id", "?"), src.get("type", "")))
            continue
        models = []
        for e in by_source.get(src.get("id"), []):
            seen_entry_ids.add(id(e))
            m = _entry_model(e)
            if m and m not in models:
                models.append(m)
        name, renamed = unique_name(_first(src, "name", "id") or "导入的提供商",
                                    taken["providers"])
        if renamed:
            renames.append("提供商「%s」已存在，改名为「%s」"
                           % (_first(src, "name", "id"), name))
        out.append({"name": name, "type": ptype,
                    "baseUrl": _first(src, "api_base", "apiBase", "base_url",
                                      "baseUrl"),
                    "apiKey": (_key_list(src.get("key"))
                               or _key_list(src.get("api_key"))
                               or [""])[0],
                    "models": models,
                    "enabled": bool(src.get("enable", src.get("enabled", True))),
                    "_src_id": src.get("id", ""),
                    "_src_name": _first(src, "name", "id")})
    # 旧版 provider：每项自带 key/api_base/model_config，按端点+Key 合并
    groups = {}
    for e in entries:
        if id(e) in seen_entry_ids:
            continue
        ptype = _provider_kind(e)
        if ptype is None:
            warnings.append("跳过不支持的提供商类型：%s（%s）"
                            % (e.get("id", "?"), e.get("type", "")))
            continue
        key = (_key_list(e.get("key")) or _key_list(e.get("api_key")) or [""])[0]
        base = _first(e, "api_base", "apiBase", "base_url", "baseUrl")
        gk = (ptype, base, key)
        if gk not in groups:
            raw_name = _first(e, "name") or _provider_name_from_id(e.get("id"))
            name, renamed = unique_name(raw_name, taken["providers"])
            if renamed:
                renames.append("提供商「%s」已存在，改名为「%s」" % (raw_name, name))
            groups[gk] = {"name": name, "type": ptype, "baseUrl": base,
                          "apiKey": key, "models": [],
                          "enabled": bool(e.get("enable", e.get("enabled", True))),
                          "_src_id": e.get("id", ""), "_src_name": raw_name,
                          "_entry_ids": []}
            out.append(groups[gk])
        groups[gk]["_entry_ids"].append(e.get("id", ""))
        m = _entry_model(e)
        if m and m not in groups[gk]["models"]:
            groups[gk]["models"].append(m)
    return out


def _provider_kind(d):
    t = ("%s %s" % (d.get("provider_type", ""), d.get("type", ""))).lower()
    if "embedding" in t or "embed" in t or "rerank" in t:
        return "embed"
    if any(x in t for x in ("tts", "stt", "speech", "image", "video")):
        return None
    return "chat"


def _entry_model(e):
    m = _s(e.get("model"))
    if m:
        return m
    mc = e.get("model_config")
    if isinstance(mc, dict):
        return _s(mc.get("model"))
    return ""


def _provider_name_from_id(pid):
    pid = _s(pid)
    return pid.split("/")[0] if pid else "导入的提供商"


def _plan_personas(data, taken, warnings, renames):
    out = []
    raw = data.get("persona") or data.get("personas") or []
    if isinstance(raw, dict):
        raw = [raw]
    for per in raw:
        if not isinstance(per, dict):
            continue
        raw_name = _first(per, "name", "id") or "导入的人格"
        name, renamed = unique_name(raw_name, taken["personas"])
        if renamed:
            renames.append("人格「%s」已存在，改名为「%s」" % (raw_name, name))
        extra = per.get("_skybot") or {}
        examples = _s(per.get("examples")) or _s(extra.get("examples"))
        if not examples and isinstance(per.get("begin_dialogs"), list):
            lines = []
            for i, d in enumerate(per["begin_dialogs"]):
                if isinstance(d, dict):
                    role = "用户" if d.get("role") == "user" else "助手"
                    lines.append("%s：%s" % (role, d.get("content", "")))
                elif _s(d):
                    lines.append("%s：%s" % ("用户" if i % 2 == 0 else "助手", d))
            examples = "\n".join(lines)
        try:
            temp = float(per.get("temperature", extra.get("temperature", 0.7)))
        except Exception:
            temp = 0.7
        out.append({"name": name,
                    "prompt": _first(per, "prompt", "system_prompt",
                                     "systemPrompt"),
                    "opening": _s(per.get("opening")) or _s(extra.get("opening")),
                    "temperature": temp, "examples": examples,
                    "_src_name": raw_name})
    return out


def _plan_bots(data, taken, warnings, renames):
    out = []
    raw = data.get("platform") or data.get("platforms") or data.get("bots") or []
    if isinstance(raw, dict):
        raw = [raw]
    for b in raw:
        if not isinstance(b, dict):
            continue
        if "platform" in b and "cfg" in b:  # SkyBOT 原生机器人
            plat, c = b.get("platform"), dict(b.get("cfg") or {})
            raw_name = b.get("name") or plat
        else:
            plat = PLATFORM_IN.get(_s(b.get("type")).lower())
            if not plat:
                warnings.append("跳过 SkyBOT 不支持的平台：%s（%s）"
                                % (b.get("id", "?"), b.get("type", "")))
                continue
            raw_name = _first(b, "name", "id") or plat
            c = _import_bot_cfg(plat, b)
        if plat not in ("wechat", "qq", "qqofficial", "discord",
                        "telegram", "matrix"):
            warnings.append("跳过不支持的机器人平台：%s" % plat)
            continue
        name, renamed = unique_name(raw_name, taken["bots"])
        if renamed:
            renames.append("机器人「%s」已存在，改名为「%s」" % (raw_name, name))
        out.append({"name": name, "platform": plat, "enabled": False,
                    "cfg": c, "_src_name": raw_name,
                    "_profile_name": _s(b.get("_profile_name"))})
    # SkyBOT 导出里机器人->配置文件名映射
    mapping = ((data.get("_skybot") or {}).get("bots_profile") or {})
    for b in out:
        if not b["_profile_name"] and mapping.get(b["_src_name"]):
            b["_profile_name"] = mapping[b["_src_name"]]
    return out


def _import_bot_cfg(plat, b):
    if plat == "qq":
        return {"onebotReverse": True,
                "onebotPort": int(b.get("ws_reverse_port") or _allocate_onebot_port(())),
                "onebotForward": _s(b.get("_skybot_onebot_forward")),
                "onebotToken": _first(b, "ws_reverse_token", "token",
                                      "access_token")}
    if plat == "qqofficial":
        return {"appId": str(_first(b, "appid", "app_id", "appId") or ""),
                "appSecret": _first(b, "secret", "app_secret", "appSecret"),
                "sandbox": bool(b.get("sandbox"))}
    if plat == "discord":
        return {"token": _first(b, "discord_token", "token")}
    if plat == "telegram":
        return {"token": _first(b, "telegram_token", "token")}
    if plat == "matrix":
        return {"homeserver": _first(b, "homeserver", "home_server"),
                "token": _first(b, "access_token", "token")}
    return {}


def _plan_profiles(data, cfg, providers, personas, taken, warnings, renames):
    out = []
    sky_profiles = ((data.get("_skybot") or {}).get("profiles")
                    or data.get("profiles") or [])
    for prof in sky_profiles:
        if not isinstance(prof, dict):
            continue
        raw_name = prof.get("name") or "导入的配置"
        name, renamed = unique_name(raw_name, taken["profiles"])
        if renamed:
            renames.append("配置文件「%s」已存在，改名为「%s」" % (raw_name, name))
        item = {k: copy.deepcopy(v) for k, v in prof.items()
                if k not in ("id", "providerId", "personaId",
                             "providerName", "personaName")}
        item["name"] = name
        item["_provider_name"] = prof.get("providerName", "")
        item["_persona_name"] = prof.get("personaName", "")
        item["_model"] = prof.get("model", "")
        out.append(item)
    if out:
        return out
    # AstrBot 单个配置文件 / cmd_config：用 provider_settings 合成一个配置文件
    ps = data.get("provider_settings") or {}
    if not (ps or providers or personas):
        return out
    raw_name = _s(data.get("name")) or "AstrBot 导入配置"
    name, renamed = unique_name(raw_name, taken["profiles"])
    if renamed:
        renames.append("配置文件「%s」已存在，改名为「%s」" % (raw_name, name))
    default_pid = _s(ps.get("default_provider_id")) or _s(
        (((data.get("agent_runner") or {}).get("config") or {})
         .get("model") or {}).get("provider_id"))
    prov_name, model = "", ""
    for p in providers:
        entry_ids = p.get("_entry_ids") or [
            "%s/%s" % (p.get("_src_id"), m) for m in p["models"]]
        if default_pid and default_pid in entry_ids:
            prov_name = p["_src_name"]
            model = default_pid.split("/", 1)[1] if "/" in default_pid else (
                p["models"][0] if p["models"] else "")
            break
    if not prov_name and providers:
        chat = [p for p in providers if p["type"] == "chat"] or providers
        prov_name = chat[0]["_src_name"]
        model = chat[0]["models"][0] if chat[0]["models"] else ""
    wake = data.get("wake_prefix") or []
    if isinstance(wake, str):
        wake = [wake]
    ctx = ps.get("max_context_length")
    out.append({
        "name": name, "_provider_name": prov_name, "_model": model,
        "_persona_name": _s(ps.get("default_personality")),
        "wakeWords": ", ".join(str(w) for w in wake) or "/",
        "adminIds": ", ".join(str(a) for a in (data.get("admins_id") or [])),
        "contextRounds": int(ctx) if isinstance(ctx, int) and ctx > 0 else 20,
        "style": "自然口语", "groupOnlyAt": True, "kbEnabled": True,
        "voiceEnabled": False, "imageEnabled": True,
        "keywordReplies": [], "welcome": "",
    })
    return out


def apply_import(plan, cfg, uid_fn):
    """把计划追加进 cfg（同名已在计划阶段改名），返回 summary。"""
    items = plan["_items"]
    prov_id_by_src, persona_id_by_src = {}, {}
    for p in items["providers"]:
        new = {"id": uid_fn("prov_"), "name": p["name"], "type": p["type"],
               "baseUrl": p["baseUrl"], "apiKey": p["apiKey"],
               "models": list(p["models"]), "enabled": p["enabled"]}
        cfg.setdefault("providers", []).append(new)
        prov_id_by_src[p["_src_name"]] = new["id"]
        prov_id_by_src[p["name"]] = new["id"]
    for per in items["personas"]:
        new = {"id": uid_fn("persona_"), "name": per["name"],
               "prompt": per["prompt"], "opening": per["opening"],
               "temperature": per["temperature"], "examples": per["examples"]}
        cfg.setdefault("personas", []).append(new)
        persona_id_by_src[per["_src_name"]] = new["id"]
        persona_id_by_src[per["name"]] = new["id"]
    # 已有同名（未被改名冲突时）也可被配置文件引用
    for p in cfg.get("providers") or []:
        prov_id_by_src.setdefault(p.get("name"), p.get("id"))
    for per in cfg.get("personas") or []:
        persona_id_by_src.setdefault(per.get("name"), per.get("id"))
    profile_id_by_name = {}
    for prof in items["profiles"]:
        new = {k: copy.deepcopy(v) for k, v in prof.items()
               if not k.startswith("_")}
        new["id"] = uid_fn("profile_")
        new["providerId"] = prov_id_by_src.get(prof.get("_provider_name"), "")
        new["model"] = prof.get("_model") or new.get("model", "")
        new["personaId"] = persona_id_by_src.get(prof.get("_persona_name"), "")
        new.setdefault("backupProviderId", "")
        new.setdefault("backupModel", "")
        cfg.setdefault("profiles", []).append(new)
        profile_id_by_name[prof["name"]] = new["id"]
        # 原名也映射（机器人引用的是导出时的原名）
        profile_id_by_name.setdefault(
            re.sub(r"（导入\d*）$", "", prof["name"]), new["id"])
    for p in cfg.get("profiles") or []:
        profile_id_by_name.setdefault(p.get("name"), p.get("id"))
    default_profile = (cfg["profiles"][0]["id"] if cfg.get("profiles")
                       else "profile_default")
    used_ports = set()
    for b in cfg.get("bots") or []:
        try:
            used_ports.add(int((b.get("cfg") or {}).get("onebotPort") or 0))
        except Exception:
            pass
    try:
        _console_port = int((cfg.get("settings") or {}).get("port")
                            or CONSOLE_PORT)
    except Exception:
        _console_port = CONSOLE_PORT
    for b in items["bots"]:
        c = dict(b["cfg"])
        if b["platform"] == "qq":
            try:
                port = int(c.get("onebotPort") or 0)
            except Exception:
                port = 0
            if not port or port in ASTRBOT_PORTS or port == CONSOLE_PORT \
                    or port == _console_port or port in used_ports:
                port = _allocate_onebot_port(used_ports,
                                             console_port=_console_port)
            c["onebotPort"] = port
            used_ports.add(port)
        cfg.setdefault("bots", []).append({
            "id": uid_fn("bot_"), "platform": b["platform"], "name": b["name"],
            "enabled": False,
            "profileId": profile_id_by_name.get(b.get("_profile_name"),
                                                default_profile),
            "cfg": c, "wx": {}})
    return plan["summary"]
