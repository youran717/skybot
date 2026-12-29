# -*- coding: utf-8 -*-
"""本地自动化测试：导入导出往返 + 脱敏 + 模拟 AstrBot 样本导入。"""
import copy
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "app"))
import astrbot_io as A  # noqa: E402
from main import Core, allocate_onebot_port, default_config, uid  # noqa: E402

fails = []


def check(name, cond, extra=""):
    print(("PASS " if cond else "FAIL ") + name + (" " + str(extra) if extra and not cond else ""))
    if not cond:
        fails.append(name)


def sample_cfg():
    cfg = default_config()
    cfg["providers"][0]["apiKey"] = "sk-secret-AAA111"
    cfg["profiles"][0]["providerId"] = cfg["providers"][0]["id"]
    cfg["profiles"][0]["model"] = "deepseek-chat"
    cfg["bots"][1].update({"enabled": True})  # qq
    cfg["bots"][1]["cfg"]["onebotToken"] = "onebot-secret-222"
    cfg["bots"][3]["cfg"]["token"] = "discord-secret-333"  # discord
    cfg["bots"][2]["cfg"].update({"appId": "12345", "appSecret": "qqsec-444"})
    return cfg


cfg = sample_cfg()

# 1. 导出结构 + 脱敏
exp = A.export_astrbot(cfg, include_secrets=False)
text = json.dumps(exp, ensure_ascii=False)
for secret in ("sk-secret-AAA111", "onebot-secret-222",
               "discord-secret-333", "qqsec-444"):
    check("脱敏不含 " + secret, secret not in text)
check("导出有 provider_sources", bool(exp["provider_sources"]))
check("导出 provider 每模型一项带 source",
      all(e.get("provider_source_id") and e.get("model") for e in exp["provider"]))
check("导出 default_provider_id 指向 deepseek-chat",
      exp["provider_settings"]["default_provider_id"].endswith("/deepseek-chat"),
      exp["provider_settings"]["default_provider_id"])
check("导出 persona 带 prompt/begin_dialogs",
      exp["persona"] and exp["persona"][0]["prompt"]
      and isinstance(exp["persona"][0]["begin_dialogs"], list))
check("导出 platform 含 aiocqhttp/qq_official/discord/telegram",
      {"aiocqhttp", "qq_official", "discord", "telegram"}
      <= {p["type"] for p in exp["platform"]})

# 2. 含密钥导出
exp_s = A.export_astrbot(cfg, include_secrets=True)
text_s = json.dumps(exp_s, ensure_ascii=False)
check("含密钥导出带 Key/Token",
      "sk-secret-AAA111" in text_s and "discord-secret-333" in text_s)

# 3. 往返：导回空配置（改名冲突 + 引用恢复）
cfg2 = sample_cfg()  # 同名已存在 -> 应改名不覆盖
before = (len(cfg2["providers"]), len(cfg2["personas"]),
          len(cfg2["profiles"]), len(cfg2["bots"]))
plan = A.plan_import(A.parse_import_text(text_s), cfg2)
check("预览计数", plan["summary"]["counts"]["providers"] == len(cfg["providers"])
      and plan["summary"]["counts"]["bots"] == len(cfg["bots"]),
      plan["summary"]["counts"])
check("预览有改名提示", bool(plan["summary"]["renames"]))
check("预览检出密钥", plan["summary"]["secretsPresent"] is True)
A.apply_import(plan, cfg2, uid)
check("导入后数量增加且原有保留",
      len(cfg2["providers"]) == before[0] * 2
      and len(cfg2["bots"]) == before[3] * 2)
new_prof = cfg2["profiles"][-1]
prov = next(p for p in cfg2["providers"] if p["id"] == new_prof["providerId"])
check("往返配置文件引用恢复到导入的提供商+模型",
      prov["name"].endswith("（导入）") and new_prof["model"] == "deepseek-chat",
      (prov["name"], new_prof["model"]))
check("往返人格引用恢复", any(p["id"] == new_prof["personaId"]
                              for p in cfg2["personas"]))
imp_bots = cfg2["bots"][before[3]:]
check("导入机器人全部禁用", all(not b["enabled"] for b in imp_bots))
qq_ports = [b["cfg"]["onebotPort"] for b in cfg2["bots"] if b["platform"] == "qq"]
check("QQ 端口冲突自动错开", len(qq_ports) == len(set(qq_ports)), qq_ports)
check("往返密钥进本机配置",
      any(p["apiKey"] == "sk-secret-AAA111" for p in cfg2["providers"][before[0]:]))

# 4. 脱敏导出导回：无密钥 + 警告
cfg3 = default_config()
plan3 = A.plan_import(A.parse_import_text(text), cfg3)
check("脱敏导入预览无密钥且有补填警告",
      plan3["summary"]["secretsPresent"] is False
      and any("补填" in w for w in plan3["summary"]["warnings"]))

# 5. 模拟 AstrBot cmd_config（新版 provider_sources）
astr = {
    "config_version": 2,
    "platform_settings": {"unique_session": False},
    "provider_sources": [
        {"id": "deepseek", "provider": "openai",
         "type": "openai_chat_completion", "provider_type": "chat_completion",
         "enable": True, "key": ["sk-astr-999"],
         "api_base": "https://api.deepseek.com/v1"},
        {"id": "emb", "type": "openai_embedding",
         "provider_type": "embedding", "enable": True,
         "key": ["sk-emb"], "api_base": "https://api.example.com/v1"},
        {"id": "voice", "type": "openai_tts", "provider_type": "tts",
         "enable": True, "key": [], "api_base": ""}],
    "provider": [
        {"id": "deepseek/deepseek-chat", "provider_source_id": "deepseek",
         "model": "deepseek-chat", "modalities": ["text"]},
        {"id": "deepseek/deepseek-reasoner", "provider_source_id": "deepseek",
         "model": "deepseek-reasoner"},
        {"id": "emb/text-emb", "provider_source_id": "emb", "model": "text-emb"}],
    "provider_settings": {"default_provider_id": "deepseek/deepseek-reasoner",
                          "default_personality": "猫娘",
                          "max_context_length": 30},
    "platform": [
        {"id": "myqq", "type": "aiocqhttp", "enable": True,
         "ws_reverse_host": "0.0.0.0", "ws_reverse_port": 6199,
         "ws_reverse_token": "tok-qq"},
        {"id": "mytg", "type": "telegram", "enable": True,
         "telegram_token": "123:abc"},
        {"id": "feishu1", "type": "lark", "enable": True}],
    "persona": [{"name": "猫娘", "prompt": "你是猫娘。",
                 "begin_dialogs": ["你好", "喵~"]}],
    "wake_prefix": ["/", "小天"],
    "admins_id": ["10001"],
}
cfg4 = default_config()
plan4 = A.plan_import(A.parse_import_text(json.dumps(astr)), cfg4)
s4 = plan4["summary"]
check("AstrBot样本: 提供商2(跳过tts)", s4["counts"]["providers"] == 2, s4)
check("AstrBot样本: 跳过lark有警告", any("lark" in w for w in s4["warnings"]))
A.apply_import(plan4, cfg4, uid)
ds = next(p for p in cfg4["providers"] if p["name"].startswith("deepseek"))
check("AstrBot样本: 模型合并", ds["models"] == ["deepseek-chat", "deepseek-reasoner"]
      and ds["apiKey"] == "sk-astr-999" and ds["baseUrl"].endswith("/v1"))
emb = next(p for p in cfg4["providers"] if p["name"].startswith("emb"))
check("AstrBot样本: embedding 类型", emb["type"] == "embed")
prof4 = cfg4["profiles"][-1]
check("AstrBot样本: 合成配置文件默认模型/人格/唤醒词",
      prof4["model"] == "deepseek-reasoner"
      and prof4["providerId"] == ds["id"]
      and "小天" in prof4["wakeWords"] and prof4["contextRounds"] == 30,
      prof4)
per4 = next(p for p in cfg4["personas"] if p["name"].startswith("猫娘"))
check("AstrBot样本: 人格 prompt/示例", per4["prompt"] == "你是猫娘。"
      and "喵" in per4["examples"] and prof4["personaId"] == per4["id"])
qq4 = next(b for b in cfg4["bots"] if b["name"] == "myqq")
check("AstrBot样本: aiocqhttp->QQ端口6199自动换7495/token/禁用",
      qq4["platform"] == "qq" and qq4["cfg"]["onebotPort"] == 7495
      and qq4["cfg"]["onebotToken"] == "tok-qq" and not qq4["enabled"])

# 6. 旧版 AstrBot provider（自带 key/api_base/model_config）
old = {"provider": [
    {"id": "openai_1", "type": "openai_chat_completion", "enable": True,
     "key": ["sk-old"], "api_base": "https://api.openai.com/v1",
     "model_config": {"model": "gpt-4o-mini"}},
    {"id": "openai_2", "type": "openai_chat_completion", "enable": True,
     "key": ["sk-old"], "api_base": "https://api.openai.com/v1",
     "model_config": {"model": "gpt-4o"}}],
    "provider_settings": {"default_provider_id": "openai_2"}}
cfg5 = default_config()
plan5 = A.plan_import(old, cfg5)
A.apply_import(plan5, cfg5, uid)
check("旧版 provider 按端点合并成一个提供商两模型",
      plan5["summary"]["counts"]["providers"] == 1
      and cfg5["providers"][-1]["models"] == ["gpt-4o-mini", "gpt-4o"],
      plan5["summary"])

# 7. 单个 abconf 配置文件（只有 provider_settings/platform_settings）
abconf = {"provider_settings": {"default_personality": "default",
                                "max_context_length": 10},
          "platform_settings": {"unique_session": True},
          "wake_prefix": ["!"]}
cfg6 = default_config()
plan6 = A.plan_import(abconf, cfg6)
check("单个配置文件可导入成配置文件", plan6["summary"]["counts"]["profiles"] == 1)

# 8. 错误中文提示
for bad, label in [("", "空文件"), ("{不是json", "坏JSON"),
                   ('{"foo": 1}', "无可导入内容")]:
    try:
        A.plan_import(A.parse_import_text(bad), default_config())
        check("报错: " + label, False)
    except ValueError as e:
        check("报错中文: " + label, any("\u4e00" <= ch <= "\u9fff" for ch in str(e)),
              str(e))

# 9. BOM + 注释容错
plan9 = A.plan_import(A.parse_import_text(
    "\ufeff// 注释\n" + json.dumps({"persona": [{"name": "x", "prompt": "y"}]})),
    default_config())
check("BOM/注释容错", plan9["summary"]["counts"]["personas"] == 1)

# 10. 端口统一 7493：默认、旧配置迁移、QQ 分配避冲突
cfgp = default_config()
check("默认控制台7493/QQ首个7494",
      cfgp["settings"]["port"] == 7493
      and cfgp["bots"][1]["cfg"]["onebotPort"] == 7494)
check("QQ从7493起分配避开已用7494->7495",
      allocate_onebot_port({7494}) == 7495)
for legacy in (7473, 6185, 6199):
    old_cfg = default_config()
    old_cfg["settings"]["port"] = legacy
    fake = object.__new__(Core)
    fake.config = old_cfg
    check("旧控制台%d自动迁7493" % legacy,
          fake._migrate_ports() and old_cfg["settings"]["port"] == 7493)
old_cfg = default_config()
old_cfg["settings"]["port"] = 7473
old_cfg["bots"][1]["cfg"]["onebotPort"] = 7493
fake = object.__new__(Core)
fake.config = old_cfg
fake._migrate_ports()
check("QQ撞控制台7493时改分配7494",
      old_cfg["bots"][1]["cfg"]["onebotPort"] == 7494)

print("\n%d 项失败" % len(fails), fails)
sys.exit(1 if fails else 0)
