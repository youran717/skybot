package com.youran.skybot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AstrBot 配置导入 / 导出（与 Windows 版同一映射口径）。
 *
 * AstrBot 真实结构（data/cmd_config.json，v4 多配置文件）：
 *   config_version:2
 *   provider: [{id,type:"openai_chat_completion",enable,key:[...],api_base,
 *               model_config:{model}}]（仅 cmd_config 生效）
 *   platform: [{id,type:"aiocqhttp"|"qq_official"|"discord"|"telegram"|...,
 *               enable, ws_reverse_host, ws_reverse_port, token / appid, secret / ...}]
 *   persona:  [{name,prompt,begin_dialogs:[],mood_imitation_dialogs:[]}]（旧字段，
 *               v4 人格迁到数据库，但 cmd_config 里仍保留此数组）
 *   provider_settings: {default_provider_id,default_image_caption_provider_id,
 *               default_personality,persona_pool,provider_pool,max_context_length,...}
 *   provider_stt_settings / provider_tts_settings: {enable,provider_id}
 *   platform_settings: {unique_session,rate_limit,enable_id_white_list,...}
 *   wake_prefix: ["/"]，admins_id: []
 * 单个配置文件（data/config/abconf_*.json）是同一结构去掉 provider/platform
 * （那两项只在 cmd_config 生效），靠 provider_settings 引用已配好的提供商/人格。
 *
 * SkyBOT 独有项（提供商类别、称呼/唤醒词/回复风格、机器人绑哪个配置文件、
 * 配置文件全参数）放 skybot_ 前缀字段 / _skybot.profiles，AstrBot 忽略未知
 * 字段，SkyBOT 导入时靠它们完整还原；没有这些字段的纯 AstrBot 文件也能导入。
 * 密钥默认脱敏（写空字符串），勾选包含密钥才写真实值。
 */
class AstrBotIO {

    // ---------------- 通用小工具 ----------------
    static String s(JSONObject o, String k) {
        return o == null ? "" : o.optString(k, "").trim();
    }
    static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = s(o, k);
            if (v.length() > 0) return v;
        }
        return "";
    }
    static JSONArray arr(JSONObject o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            JSONArray a = o.optJSONArray(k);
            if (a != null) return a;
        }
        return null;
    }
    static JSONObject obj(JSONObject o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            JSONObject v = o.optJSONObject(k);
            if (v != null) return v;
        }
        return null;
    }
    /** 名字去重：同名改名不覆盖，依次加（导入）（导入2）… */
    static String uniqueName(Set<String> used, String name, String fallback) {
        String base = name == null ? "" : name.trim();
        if (base.length() == 0) base = fallback;
        if (!used.contains(base)) { used.add(base); return base; }
        String cand = base + "（导入）";
        int i = 2;
        while (used.contains(cand)) cand = base + "（导入" + (i++) + "）";
        used.add(cand);
        return cand;
    }
    static Set<String> namesOf(List<JSONObject> list) {
        Set<String> out = new HashSet<String>();
        synchronized (list) {
            for (JSONObject o : list) out.add(Core.js(o, "name", "").trim());
        }
        return out;
    }
    static List<String> splitWords(String raw) {
        List<String> out = new ArrayList<String>();
        if (raw != null) {
            for (String p : raw.split("[,，、\\s]+")) {
                String t = p.trim();
                if (t.length() > 0 && !out.contains(t)) out.add(t);
            }
        }
        return out;
    }
    static String joinWords(JSONArray a) {
        StringBuilder sb = new StringBuilder();
        if (a != null) for (int i = 0; i < a.length(); i++) {
            String t = a.optString(i, "").trim();
            if (t.length() == 0) continue;
            if (sb.length() > 0) sb.append("，");
            sb.append(t);
        }
        return sb.toString();
    }
    static double num(JSONObject o, String k, double def) {
        if (o == null || !o.has(k)) return def;
        try { return Double.parseDouble(String.valueOf(o.opt(k)).trim()); }
        catch (Exception e) { return def; }
    }

    // ---------------- 类型映射（双向同一口径） ----------------
    static String astrProviderType(String kind) {
        if ("stt".equals(kind)) return "openai_whisper";
        if ("tts".equals(kind)) return "openai_tts";
        if ("image".equals(kind)) return "openai_image";
        if ("rerank".equals(kind)) return "rerank";
        return "openai_chat_completion"; // chat / vision
    }
    static String skyProviderKind(JSONObject pr) {
        String k = s(pr, "skybot_kind").toLowerCase(Locale.ROOT);
        if (k.length() > 0) return k;
        String t = s(pr, "type").toLowerCase(Locale.ROOT);
        if (t.contains("whisper") || t.contains("stt") || t.contains("sensevoice")) return "stt";
        if (t.contains("tts") || t.contains("speech") || t.contains("gpt_sovits")
                || t.contains("fish")) return "tts";
        if (t.contains("rerank")) return "rerank";
        if (t.contains("image") || t.contains("dall") || t.contains("t2i")) return "image";
        return "chat";
    }
    static String astrPlatformType(String platform) {
        if ("qq".equals(platform)) return "aiocqhttp";
        if ("qqofficial".equals(platform)) return "qq_official";
        if ("wechat".equals(platform)) return "weixin";
        return platform; // discord / telegram / matrix 同名
    }
    /** AstrBot 平台 type -> SkyBOT platform，不支持返回空串。 */
    static String skyPlatform(String type) {
        String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        if (t.equals("aiocqhttp") || t.equals("onebot") || t.equals("onebot_v11")
                || t.equals("cqhttp")) return "qq";
        if (t.equals("qq_official") || t.equals("qqofficial")) return "qqofficial";
        if (t.equals("discord")) return "discord";
        if (t.equals("telegram")) return "telegram";
        if (t.equals("matrix")) return "matrix";
        if (t.equals("weixin") || t.equals("wechat") || t.equals("weixin_oc")
                || t.equals("clawbot")) return "wechat";
        return "";
    }

    // ---------------- 导出 ----------------
    static String exportAstrBot(Core core, boolean includeSecrets) {
        try {
            JSONObject root = new JSONObject();
            root.put("config_version", 2);

            // 提供商：id 用名字（同名加类别后缀去重），配置引用靠这个 id
            List<JSONObject> provs = core.providers();
            Map<String, String> provAstrId = new HashMap<String, String>();
            Set<String> usedProvIds = new HashSet<String>();
            JSONArray provArr = new JSONArray();
            for (JSONObject pr : provs) {
                String kind = Core.providerKind(pr);
                String name = Core.js(pr, "name", "").trim();
                if (name.length() == 0) name = "模型提供商";
                String astrId = name;
                if (usedProvIds.contains(astrId)) astrId = name + "（" + kind + "）";
                int i = 2;
                while (usedProvIds.contains(astrId)) astrId = name + "（" + kind + (i++) + "）";
                usedProvIds.add(astrId);
                provAstrId.put(Core.js(pr, "id", ""), astrId);
                JSONObject p = new JSONObject();
                p.put("id", astrId);
                p.put("type", astrProviderType(kind));
                p.put("enable", true);
                JSONArray keys = new JSONArray();
                String key = Core.js(pr, "key", "").trim();
                if (includeSecrets && key.length() > 0) keys.put(key);
                p.put("key", keys);
                p.put("api_base", Core.js(pr, "base", "").trim());
                JSONObject mc = new JSONObject();
                mc.put("model", Core.js(pr, "model", "").trim());
                p.put("model_config", mc);
                p.put("skybot_kind", kind);
                p.put("skybot_name", name);
                provArr.put(p);
            }
            root.put("provider", provArr);

            // 人格
            Map<String, String> personaAstrName = new HashMap<String, String>();
            Set<String> usedPersonaNames = new HashSet<String>();
            JSONArray personaArr = new JSONArray();
            synchronized (core.personas) {
                for (JSONObject pe : core.personas) {
                    String name = Core.js(pe, "name", "").trim();
                    if (name.length() == 0) name = "人设";
                    String astrName = name;
                    int i = 2;
                    while (usedPersonaNames.contains(astrName))
                        astrName = name + "（" + (i++) + "）";
                    usedPersonaNames.add(astrName);
                    personaAstrName.put(Core.js(pe, "id", ""), astrName);
                    JSONObject p = new JSONObject();
                    p.put("name", astrName);
                    p.put("prompt", Core.js(pe, "prompt", ""));
                    p.put("begin_dialogs", new JSONArray());
                    p.put("mood_imitation_dialogs", new JSONArray());
                    p.put("skybot_name", name);
                    p.put("skybot_owner_call", Core.js(pe, "ownerCall", ""));
                    p.put("skybot_wake_words", Core.js(pe, "wakeWords", ""));
                    p.put("skybot_reply_style", Core.js(pe, "replyStyle", ""));
                    p.put("skybot_reply_len", Core.js(pe, "replyLen", "适中"));
                    personaArr.put(p);
                }
            }
            root.put("persona", personaArr);

            // 机器人 -> platform
            Set<String> usedBotIds = new HashSet<String>();
            JSONArray platArr = new JSONArray();
            synchronized (core.bots) {
                for (JSONObject b : core.bots) {
                    String platform = Core.js(b, "platform", "");
                    String name = Core.js(b, "name", "").trim();
                    if (name.length() == 0) name = "机器人";
                    String astrId = name;
                    int i = 2;
                    while (usedBotIds.contains(astrId)) astrId = name + "（" + (i++) + "）";
                    usedBotIds.add(astrId);
                    JSONObject p = new JSONObject();
                    p.put("id", astrId);
                    p.put("type", astrPlatformType(platform));
                    p.put("enable", Core.jb(b, "enabled", true));
                    if ("qq".equals(platform)) {
                        p.put("ws_reverse_host", "0.0.0.0");
                        p.put("ws_reverse_port", Core.ji(b, "onebotPort", 7493));
                        p.put("token", includeSecrets
                                ? Core.js(b, "onebotToken", "") : "");
                        p.put("skybot_onebot_reverse", Core.jb(b, "onebotReverse", true));
                        p.put("skybot_onebot_forward", Core.js(b, "onebotForward", ""));
                    } else if ("qqofficial".equals(platform)) {
                        p.put("appid", Core.js(b, "appId", ""));
                        p.put("secret", includeSecrets ? Core.js(b, "secret", "") : "");
                        p.put("skybot_sandbox", Core.jb(b, "sandbox", false));
                    } else if ("discord".equals(platform)) {
                        p.put("discord_token", includeSecrets
                                ? Core.js(b, "discordToken", "") : "");
                    } else if ("telegram".equals(platform)) {
                        p.put("telegram_token", includeSecrets
                                ? Core.js(b, "telegramToken", "") : "");
                    } else if ("matrix".equals(platform)) {
                        p.put("matrix_homeserver", Core.js(b, "matrixServer", ""));
                        p.put("matrix_access_token", includeSecrets
                                ? Core.js(b, "matrixToken", "") : "");
                    } else if ("wechat".equals(platform)) {
                        // 微信登录态不导出，换机需重新扫码
                        p.put("skybot_note", "微信登录态不导出，导入后重新扫码登录");
                    }
                    JSONObject cfg = core.configOfBot(b);
                    p.put("skybot_name", name);
                    p.put("skybot_config_name",
                            cfg == null ? "" : Core.js(cfg, "name", ""));
                    platArr.put(p);
                }
            }
            root.put("platform", platArr);

            // 配置文件 -> 每个一份 AstrBot 式 profile；顶层放当前试聊配置文件
            JSONObject active = core.configById(core.cfg("activeConfigId", ""));
            JSONArray profiles = new JSONArray();
            synchronized (core.configs) {
                for (JSONObject c : core.configs)
                    profiles.put(profileOf(core, c, provAstrId, personaAstrName));
            }
            if (active != null) {
                JSONObject ap = profileOf(core, active, provAstrId, personaAstrName);
                root.put("platform_settings", ap.optJSONObject("platform_settings"));
                root.put("provider_settings", ap.optJSONObject("provider_settings"));
                root.put("provider_stt_settings", ap.optJSONObject("provider_stt_settings"));
                root.put("provider_tts_settings", ap.optJSONObject("provider_tts_settings"));
                root.put("wake_prefix", ap.optJSONArray("wake_prefix"));
            }
            root.put("admins_id", new JSONArray());
            root.put("timezone", "Asia/Shanghai");

            JSONObject meta = new JSONObject();
            meta.put("app", "skybot");
            meta.put("version", Core.APP_VERSION);
            meta.put("exported_at", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    Locale.CHINA).format(new Date()));
            meta.put("secrets_included", includeSecrets);
            meta.put("active_config_name",
                    active == null ? "" : Core.js(active, "name", ""));
            meta.put("profiles", profiles);
            root.put("_skybot", meta);
            return root.toString(2);
        } catch (Exception e) {
            return "{\"error\":\"导出失败（中文提示：生成 AstrBot 配置出错）："
                    + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}";
        }
    }

    /** 一个 SkyBOT 配置文件 -> AstrBot profile（provider_settings 等 + skybot 全参数）。 */
    static JSONObject profileOf(Core core, JSONObject c,
                                Map<String, String> provAstrId,
                                Map<String, String> personaAstrName) throws Exception {
        JSONObject prof = new JSONObject();
        prof.put("name", Core.js(c, "name", "配置文件"));
        JSONObject ps = new JSONObject();
        ps.put("enable", !c.has("aiOn") || Core.jb(c, "aiOn", true));
        ps.put("default_provider_id",
                refOrEmpty(provAstrId, Core.js(c, "providerId", "")));
        ps.put("default_image_caption_provider_id",
                refOrEmpty(provAstrId, Core.js(c, "visionProviderId", "")));
        String personaAstr = personaAstrName.get(Core.js(c, "personaId", ""));
        ps.put("default_personality", personaAstr == null ? "default" : personaAstr);
        JSONArray pool = new JSONArray(); pool.put("*");
        ps.put("persona_pool", pool);
        JSONArray ppool = new JSONArray(); ppool.put("*");
        ps.put("provider_pool", ppool);
        int rounds = parseInt(Core.js(c, "aiRounds", "10"), 10);
        ps.put("max_context_length", rounds > 0 ? rounds * 2 : -1);
        ps.put("skybot_backup_provider_id",
                refOrEmpty(provAstrId, Core.js(c, "backupProviderId", "")));
        ps.put("skybot_image_provider_id",
                refOrEmpty(provAstrId, Core.js(c, "imageProviderId", "")));
        ps.put("skybot_rerank_provider_id",
                refOrEmpty(provAstrId, Core.js(c, "rerankProviderId", "")));
        prof.put("provider_settings", ps);

        JSONObject stt = new JSONObject();
        String sttId = refOrEmpty(provAstrId, Core.js(c, "sttProviderId", ""));
        stt.put("enable", sttId.length() > 0);
        stt.put("provider_id", sttId);
        prof.put("provider_stt_settings", stt);
        JSONObject tts = new JSONObject();
        String ttsId = refOrEmpty(provAstrId, Core.js(c, "ttsProviderId", ""));
        tts.put("enable", ttsId.length() > 0);
        tts.put("provider_id", ttsId);
        prof.put("provider_tts_settings", tts);

        JSONObject plat = new JSONObject();
        plat.put("unique_session", false);
        JSONObject rate = new JSONObject();
        rate.put("time", 60);
        int perMin = Core.ji(c, "rateUserPerMin", 0);
        rate.put("count", perMin > 0 ? perMin : 30);
        rate.put("strategy", "stall");
        plat.put("rate_limit", rate);
        plat.put("enable_id_white_list", false);
        plat.put("id_whitelist", new JSONArray());
        plat.put("reply_with_mention", Core.jb(c, "groupOnlyAt", true));
        prof.put("platform_settings", plat);

        JSONArray wake = new JSONArray();
        List<String> words = splitWords(Core.js(c, "wakeWords", ""));
        if (words.isEmpty()) wake.put("/");
        else for (String w : words) wake.put(w);
        prof.put("wake_prefix", wake);

        // SkyBOT 全参数原样带上（配置文件里没有密钥，API 只在提供商页）
        JSONObject sky = new JSONObject(c.toString());
        sky.remove("id"); sky.remove("personaId");
        sky.remove("providerId"); sky.remove("backupProviderId");
        sky.remove("visionProviderId"); sky.remove("imageProviderId");
        sky.remove("sttProviderId"); sky.remove("ttsProviderId");
        sky.remove("rerankProviderId");
        sky.remove("aiBase"); sky.remove("aiKey"); sky.remove("aiModel");
        sky.remove("aiBase2"); sky.remove("aiKey2"); sky.remove("aiModel2");
        prof.put("skybot", sky);
        return prof;
    }
    static String refOrEmpty(Map<String, String> map, String id) {
        String v = id == null ? null : map.get(id);
        return v == null ? "" : v;
    }
    static int parseInt(String v, int def) {
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return def; }
    }

    // ---------------- 导入 ----------------
    static String importAstrBot(Core core, String json) {
        try {
            String text = json == null ? "" : json.trim();
            if (text.length() == 0)
                return "导入失败：文件是空的（中文提示：选一个 AstrBot 配置 JSON 再试）";
            JSONObject root;
            if (text.startsWith("[")) {
                // 容错：顶层直接是数组，当作一串条目逐个分类
                JSONArray a = new JSONArray(text);
                root = new JSONObject();
                JSONArray prov = new JSONArray(), pers = new JSONArray(),
                        plat = new JSONArray();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    if (o.has("api_base") || o.has("model_config")) prov.put(o);
                    else if (skyPlatform(s(o, "type")).length() > 0) plat.put(o);
                    else if (o.has("prompt")) pers.put(o);
                }
                root.put("provider", prov); root.put("persona", pers);
                root.put("platform", plat);
            } else {
                root = new JSONObject(text);
            }

            // 收集各部分：cmd_config 整份 / 单个 profile / SkyBOT 导出 / 旧备份
            JSONArray provRaw = arr(root, "provider", "providers", "providersSafe");
            JSONArray personaRaw = arr(root, "persona", "personas");
            JSONArray platRaw = arr(root, "platform", "platforms", "bots", "botsSafe");
            JSONArray profilesRaw = null;
            JSONObject meta = obj(root, "_skybot", "skybot");
            if (meta != null) profilesRaw = arr(meta, "profiles");
            if (profilesRaw == null)
                profilesRaw = arr(root, "skybot_profiles", "profiles", "configsSafe");

            // 单个条目文件
            if (provRaw == null && personaRaw == null && platRaw == null
                    && profilesRaw == null) {
                if (root.has("api_base") || root.has("model_config")
                        || root.has("apiBase")) {
                    provRaw = new JSONArray(); provRaw.put(root);
                } else if (skyPlatform(s(root, "type")).length() > 0
                        || root.has("ws_reverse_port") || root.has("appid")) {
                    platRaw = new JSONArray(); platRaw.put(root);
                } else if (root.has("prompt")) {
                    personaRaw = new JSONArray(); personaRaw.put(root);
                }
            }
            boolean hasSettings = root.has("provider_settings")
                    || root.has("platform_settings") || root.has("wake_prefix");
            if (provRaw == null && personaRaw == null && platRaw == null
                    && profilesRaw == null && !hasSettings)
                return "导入失败：认不出这个文件（中文提示：需要 AstrBot 的 "
                        + "cmd_config.json、单个配置文件 abconf_*.json，"
                        + "或 SkyBOT 导出的 AstrBot 配置 JSON）";

            int nProv = 0, nPersona = 0, nConfig = 0, nBot = 0, skipped = 0;
            List<String> notes = new ArrayList<String>();

            // 1) 模型提供商
            Map<String, String> provIdByAstrId = new HashMap<String, String>();
            JSONObject sources = obj(root, "provider_sources");
            JSONArray sourcesArr = arr(root, "provider_sources");
            List<JSONObject> provs = core.providers();
            Set<String> usedProvNames = new HashSet<String>();
            for (JSONObject pr : provs) usedProvNames.add(Core.js(pr, "name", "").trim());
            if (provRaw != null) for (int i = 0; i < provRaw.length(); i++) {
                JSONObject o = provRaw.optJSONObject(i);
                if (o == null) { skipped++; continue; }
                // 新版 AstrBot：连接信息在 provider_sources，provider 只引用
                JSONObject src = null;
                String srcId = firstNonEmpty(o, "provider_source_id", "source_id",
                        "provider_source");
                if (srcId.length() > 0) {
                    if (sources != null) src = sources.optJSONObject(srcId);
                    if (src == null && sourcesArr != null)
                        for (int j = 0; j < sourcesArr.length(); j++) {
                            JSONObject so = sourcesArr.optJSONObject(j);
                            if (so != null && srcId.equals(s(so, "id"))) src = so;
                        }
                }
                String base = firstNonEmpty(o, "api_base", "apiBase", "base", "url",
                        "base_url");
                if (base.length() == 0 && src != null)
                    base = firstNonEmpty(src, "api_base", "base_url", "url");
                String key = keyOf(o);
                if (key.length() == 0 && src != null) key = keyOf(src);
                JSONObject mc = obj(o, "model_config");
                String model = mc != null ? s(mc, "model") : "";
                if (model.length() == 0)
                    model = firstNonEmpty(o, "model", "model_name");
                String rawName = firstNonEmpty(o, "skybot_name", "name", "id");
                if (base.length() == 0 && model.length() == 0
                        && rawName.length() == 0) { skipped++; continue; }
                String kind = skyProviderKind(o);
                JSONObject pr = new JSONObject();
                String newId = Core.newId("prov_");
                Core.jp(pr, "id", newId);
                Core.jp(pr, "kind", kind);
                Core.jp(pr, "name", uniqueName(usedProvNames, rawName, "导入的提供商"));
                Core.jp(pr, "base", base);
                Core.jp(pr, "key", key);
                Core.jp(pr, "model", model);
                provs.add(pr);
                nProv++;
                String astrId = s(o, "id");
                if (astrId.length() > 0) provIdByAstrId.put(astrId, newId);
                if (rawName.length() > 0 && !provIdByAstrId.containsKey(rawName))
                    provIdByAstrId.put(rawName, newId);
            }
            if (nProv > 0) core.saveProviders(provs);

            // 2) 人格
            Map<String, String> personaIdByAstrName = new HashMap<String, String>();
            Set<String> usedPersonaNames = namesOf(core.personas);
            if (personaRaw != null) for (int i = 0; i < personaRaw.length(); i++) {
                JSONObject o = personaRaw.optJSONObject(i);
                if (o == null) { skipped++; continue; }
                String rawName = firstNonEmpty(o, "skybot_name", "name", "id");
                String prompt = s(o, "prompt");
                JSONArray begin = arr(o, "begin_dialogs");
                if (begin != null && begin.length() > 0) {
                    StringBuilder sb = new StringBuilder(prompt);
                    sb.append("\n\n【示例对话】");
                    for (int j = 0; j < begin.length(); j++) {
                        Object d = begin.opt(j);
                        if (d instanceof JSONObject) {
                            JSONObject dm = (JSONObject) d;
                            sb.append("\n").append(s(dm, "role")).append("：")
                                    .append(s(dm, "content"));
                        } else if (d != null) sb.append("\n").append(String.valueOf(d));
                    }
                    prompt = sb.toString();
                }
                JSONObject pe = core.defaultPersonaJson(Core.newId("persona_"),
                        uniqueName(usedPersonaNames, rawName, "导入的人设"));
                Core.jp(pe, "prompt", prompt);
                Core.jp(pe, "ownerCall",
                        firstNonEmpty(o, "skybot_owner_call", "ownerCall"));
                Core.jp(pe, "wakeWords",
                        firstNonEmpty(o, "skybot_wake_words", "wakeWords"));
                Core.jp(pe, "replyStyle",
                        firstNonEmpty(o, "skybot_reply_style", "replyStyle"));
                String len = firstNonEmpty(o, "skybot_reply_len", "replyLen");
                if (len.length() > 0) Core.jp(pe, "replyLen", len);
                core.personas.add(pe);
                nPersona++;
                String astrName = s(o, "name");
                if (astrName.length() > 0)
                    personaIdByAstrName.put(astrName, Core.js(pe, "id", ""));
                if (rawName.length() > 0
                        && !personaIdByAstrName.containsKey(rawName))
                    personaIdByAstrName.put(rawName, Core.js(pe, "id", ""));
            }
            if (nPersona > 0) core.savePersonas();

            // 3) 配置文件
            Map<String, String> configIdByName = new HashMap<String, String>();
            Set<String> usedConfigNames = namesOf(core.configs);
            List<JSONObject> profileList = new ArrayList<JSONObject>();
            if (profilesRaw != null)
                for (int i = 0; i < profilesRaw.length(); i++) {
                    JSONObject o = profilesRaw.optJSONObject(i);
                    if (o != null) profileList.add(o);
                }
            if (profileList.isEmpty() && hasSettings) {
                // cmd_config 整份 / 单个 abconf：顶层设置合成一个配置文件
                JSONObject prof = new JSONObject();
                String nm = meta != null ? s(meta, "active_config_name") : "";
                if (nm.length() == 0) nm = firstNonEmpty(root, "name", "profile_name");
                prof.put("name", nm.length() > 0 ? nm : "导入的配置文件");
                String[] keys = {"provider_settings", "platform_settings",
                        "provider_stt_settings", "provider_tts_settings",
                        "wake_prefix", "admins_id"};
                for (String k : keys) if (root.has(k)) prof.put(k, root.opt(k));
                profileList.add(prof);
            }
            for (JSONObject prof : profileList) {
                JSONObject c = importProfile(core, prof, provIdByAstrId,
                        personaIdByAstrName, usedConfigNames);
                if (c == null) { skipped++; continue; }
                core.configs.add(c);
                nConfig++;
                configIdByName.put(s(prof, "name"), Core.js(c, "id", ""));
                JSONObject sky = obj(prof, "skybot");
                if (sky != null && s(sky, "name").length() > 0)
                    configIdByName.put(s(sky, "name"), Core.js(c, "id", ""));
            }
            if (nConfig > 0) core.saveConfigs();
            String firstImportedConfigId = nConfig > 0
                    ? Core.js(core.configs.get(core.configs.size() - nConfig), "id", "")
                    : (core.configs.isEmpty() ? ""
                            : Core.js(core.configs.get(0), "id", ""));

            // 4) 机器人（platform）
            Set<String> usedBotNames = namesOf(core.bots);
            if (platRaw != null) for (int i = 0; i < platRaw.length(); i++) {
                JSONObject o = platRaw.optJSONObject(i);
                if (o == null) { skipped++; continue; }
                // SkyBOT 旧备份 botsSafe 用 platform 字段，AstrBot 用 type
                String platform = skyPlatform(firstNonEmpty(o, "type", "platform"));
                if (platform.length() == 0) {
                    skipped++;
                    notes.add("跳过不支持的平台「" + firstNonEmpty(o, "type", "platform")
                            + "」");
                    continue;
                }
                String rawName = firstNonEmpty(o, "skybot_name", "name", "id");
                JSONObject b = new JSONObject();
                Core.jp(b, "id", Core.newId("bot_"));
                Core.jp(b, "platform", platform);
                Core.jp(b, "name", uniqueName(usedBotNames, rawName, "导入的机器人"));
                // 导入的机器人默认停用，避免和现有同账号机器人抢连接
                Core.jp(b, "enabled", false);
                Core.jp(b, "legacy", false);
                Core.jp(b, "avatarPreset", core.bots.size() % 4);
                String cfgName = s(o, "skybot_config_name");
                String cfgId = cfgName.length() > 0
                        ? configIdByName.get(cfgName) : null;
                Core.jp(b, "configId", cfgId != null ? cfgId : firstImportedConfigId);
                if ("qq".equals(platform)) {
                    int port = o.optInt("ws_reverse_port",
                            o.optInt("onebotPort", 0));
                    // 端口被现有机器人占用就顺延，不抢
                    Set<Integer> usedPorts = new HashSet<Integer>();
                    synchronized (core.bots) {
                        for (JSONObject ob : core.bots)
                            if ("qq".equals(Core.js(ob, "platform", "")))
                                usedPorts.add(Core.ji(ob, "onebotPort", 0));
                    }
                    if (port <= 0 || port == 6185 || port == 6199
                            || port == 7473 || port == 7474 || usedPorts.contains(port))
                        port = core.nextOnebotPort();
                    Core.jp(b, "onebotPort", port);
                    Core.jp(b, "onebotReverse",
                            !o.has("skybot_onebot_reverse")
                                    || o.optBoolean("skybot_onebot_reverse", true));
                    Core.jp(b, "onebotForward",
                            firstNonEmpty(o, "skybot_onebot_forward", "onebotForward"));
                    Core.jp(b, "onebotToken",
                            firstNonEmpty(o, "token", "onebotToken"));
                } else if ("qqofficial".equals(platform)) {
                    Core.jp(b, "appId", firstNonEmpty(o, "appid", "appId", "app_id"));
                    Core.jp(b, "secret", s(o, "secret"));
                    Core.jp(b, "sandbox", o.optBoolean("skybot_sandbox",
                            o.optBoolean("sandbox", false)));
                } else if ("discord".equals(platform)) {
                    Core.jp(b, "discordToken",
                            firstNonEmpty(o, "discord_token", "discordToken", "token"));
                } else if ("telegram".equals(platform)) {
                    Core.jp(b, "telegramToken",
                            firstNonEmpty(o, "telegram_token", "telegramToken", "token"));
                } else if ("matrix".equals(platform)) {
                    Core.jp(b, "matrixServer", firstNonEmpty(o, "matrix_homeserver",
                            "homeserver", "matrixServer", "server"));
                    Core.jp(b, "matrixToken", firstNonEmpty(o, "matrix_access_token",
                            "access_token", "matrixToken", "token"));
                }
                core.bots.add(b);
                core.runtimes.put(Core.js(b, "id", ""), core.makeRuntime(b));
                nBot++;
            }
            if (nBot > 0) { core.saveBots(); core.syncLegacyFields(); }

            if (nProv + nPersona + nConfig + nBot == 0)
                return "导入失败：文件里没有可导入的提供商/人格/配置文件/机器人"
                        + "（中文提示：检查是不是选错了文件）";
            StringBuilder sb = new StringBuilder();
            sb.append("导入成功：模型提供商 ").append(nProv)
                    .append(" 个、人格 ").append(nPersona)
                    .append(" 个、配置文件 ").append(nConfig)
                    .append(" 个、机器人 ").append(nBot).append(" 个");
            if (skipped > 0) sb.append("，跳过 ").append(skipped).append(" 项");
            sb.append("。同名的已自动改名，没有覆盖现有配置。");
            if (nBot > 0)
                sb.append("导入的机器人默认停用，检查平台账号和密钥后再到机器人页启用；")
                        .append("微信机器人需要重新扫码登录。");
            if (meta != null && !meta.optBoolean("secrets_included", false))
                sb.append("这份导出不含密钥，提供商密钥和机器人令牌需要重新填写。");
            for (String note : notes) sb.append("\n· ").append(note);
            core.log("AstrBot 配置导入：提供商 " + nProv + "、人格 " + nPersona
                    + "、配置文件 " + nConfig + "、机器人 " + nBot
                    + "，跳过 " + skipped);
            return sb.toString();
        } catch (Exception e) {
            return "导入失败：文件不是合法的 JSON 或结构不对（中文提示："
                    + String.valueOf(e.getMessage()) + "）";
        }
    }

    static String keyOf(JSONObject o) {
        Object k = o.opt("key");
        if (k instanceof JSONArray) {
            JSONArray a = (JSONArray) k;
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i, "").trim();
                if (v.length() > 0) return v;
            }
            return "";
        }
        String v = firstNonEmpty(o, "key", "api_key", "apiKey");
        return v;
    }

    /** 一个 AstrBot profile -> SkyBOT 配置文件。 */
    static JSONObject importProfile(Core core, JSONObject prof,
                                    Map<String, String> provIdByAstrId,
                                    Map<String, String> personaIdByAstrName,
                                    Set<String> usedConfigNames) {
        try {
            JSONObject ps = obj(prof, "provider_settings");
            JSONObject sky = obj(prof, "skybot");
            // 旧备份 configsSafe：条目本身就是 SkyBOT 配置文件
            if (sky == null && ps == null && prof.has("personaId")) sky = prof;
            String rawName = s(prof, "name");
            if (rawName.length() == 0 && sky != null) rawName = s(sky, "name");
            String personaId = "";
            if (ps != null) {
                String dp = s(ps, "default_personality");
                if (dp.length() > 0 && personaIdByAstrName.containsKey(dp))
                    personaId = personaIdByAstrName.get(dp);
            }
            if (personaId.length() == 0)
                personaId = core.personas.isEmpty() ? ""
                        : Core.js(core.personas.get(0), "id", "");
            JSONObject c = core.defaultConfigJson(Core.newId("config_"),
                    uniqueName(usedConfigNames, rawName, "导入的配置文件"), personaId);

            if (ps != null) {
                putRef(c, "providerId", provIdByAstrId, s(ps, "default_provider_id"));
                putRef(c, "visionProviderId", provIdByAstrId,
                        s(ps, "default_image_caption_provider_id"));
                putRef(c, "backupProviderId", provIdByAstrId,
                        s(ps, "skybot_backup_provider_id"));
                putRef(c, "imageProviderId", provIdByAstrId,
                        s(ps, "skybot_image_provider_id"));
                putRef(c, "rerankProviderId", provIdByAstrId,
                        s(ps, "skybot_rerank_provider_id"));
                if (ps.has("enable")) Core.jp(c, "aiOn", ps.optBoolean("enable", true));
                int maxCtx = ps.optInt("max_context_length", 0);
                if (maxCtx > 0) Core.jp(c, "aiRounds", String.valueOf(
                        Math.max(1, maxCtx / 2)));
                if (ps.has("temperature"))
                    Core.jp(c, "aiTemp", String.valueOf(num(ps, "temperature", 0.7)));
                if (ps.has("top_p"))
                    Core.jp(c, "aiTopP", String.valueOf(num(ps, "top_p", 1)));
                if (ps.has("max_tokens"))
                    Core.jp(c, "aiMaxTokens",
                            String.valueOf((int) num(ps, "max_tokens", 1024)));
            }
            JSONObject stt = obj(prof, "provider_stt_settings");
            if (stt != null) putRef(c, "sttProviderId", provIdByAstrId,
                    s(stt, "provider_id"));
            JSONObject tts = obj(prof, "provider_tts_settings");
            if (tts != null) putRef(c, "ttsProviderId", provIdByAstrId,
                    s(tts, "provider_id"));
            JSONObject plat = obj(prof, "platform_settings");
            if (plat != null) {
                if (plat.has("reply_with_mention"))
                    Core.jp(c, "groupOnlyAt",
                            plat.optBoolean("reply_with_mention", true));
                JSONObject rate = obj(plat, "rate_limit");
                if (rate != null && rate.optInt("count", 0) > 0
                        && rate.optInt("time", 60) == 60)
                    Core.jp(c, "rateUserPerMin", rate.optInt("count", 0));
            }
            JSONArray wake = arr(prof, "wake_prefix");
            if (wake != null && wake.length() > 0) {
                String w = joinWords(wake);
                // AstrBot 默认唤醒前缀 "/" 不是 SkyBOT 唤醒词，别带进来
                if (!"/".equals(w)) Core.jp(c, "wakeWords", w);
            }
            if (sky != null) {
                // SkyBOT 全参数覆盖（引用类字段已在上面映射，不从这里拿旧 id）
                String[] fields = {"ownerCall", "wakeWords", "replyStyle",
                        "replyLen", "aiTemp", "aiTopP", "aiFreqPenalty",
                        "aiPresencePenalty", "aiMaxTokens", "aiRounds",
                        "aiTimeout", "pluginsOff"};
                for (String f : fields)
                    if (sky.has(f)) Core.jp(c, f, sky.optString(f, ""));
                String[] bools = {"memoryAuto", "groupOnlyAt", "dedupeOn",
                        "adminOnlyAi", "memoryOn", "aiOn"};
                for (String f : bools)
                    if (sky.has(f)) Core.jp(c, f, sky.optBoolean(f, true));
                String[] ints = {"rateUserPerMin", "rateGroupPerMin",
                        "antispamLimit"};
                for (String f : ints)
                    if (sky.has(f)) Core.jp(c, f, sky.optInt(f, 0));
            }
            return c;
        } catch (Exception e) {
            return null;
        }
    }
    static void putRef(JSONObject c, String field,
                       Map<String, String> provIdByAstrId, String astrId) {
        if (astrId == null || astrId.length() == 0) return;
        String id = provIdByAstrId.get(astrId);
        if (id != null) Core.jp(c, field, id);
    }
}
