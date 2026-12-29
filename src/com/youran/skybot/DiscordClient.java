package com.youran.skybot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Discord 官方 Bot 客户端（只用官方 Bot Token，不用个人账号 token）：
 * Gateway wss://gateway.discord.gg/?v=10&encoding=json，op10 Hello 后
 * op2 Identify，按 heartbeat_interval 发 op1 心跳，断线用 op6 Resume
 * （session_id + seq）恢复，恢复失败再重新 Identify。
 * 收 MESSAGE_CREATE（服务器频道 + 私聊），回复走 REST
 * POST /channels/{channel_id}/messages，Authorization: Bot <token>。
 *
 * Message Content Intent 是特权意图，要在 Discord 开发者后台
 * Bot 页打开 MESSAGE CONTENT INTENT 才能读普通频道消息内容；
 * 没开时 Gateway 会拒绝带该意图的 Identify，本客户端会自动降级
 * 为不带该意图重连，此时只有 @机器人 和私聊能读到内容。
 * Token 只在本机保存、只发给 Discord 官方接口，绝不写日志。
 */
public class DiscordClient {
    public interface Listener {
        void onState(boolean connected, String text);
        void onMessage(boolean guild, String channelId, String userId,
                       String msgId, String content, boolean mentioned);
        void onMedia(boolean guild, String channelId, String userId,
                     String msgId, String content, boolean mentioned,
                     String kind, String url, String filename);
        void log(String s);
    }

    private final Listener listener;
    private volatile boolean wantRun = false;
    private volatile boolean connected = false;
    private volatile String statusText = "未连接";
    private volatile Core.WsConn conn = null;
    private String token = "";
    private volatile String botId = "";
    private volatile String botName = "";
    private volatile long lastSeq = -1;
    private volatile String sessionId = "";
    private volatile String resumeUrl = "";
    private volatile boolean contentIntentOn = true;
    private volatile int generation = 0;

    public DiscordClient(Listener l) { listener = l; }

    public boolean isConnected() { return connected; }
    public String statusText() { return statusText; }
    public String botId() { return botId; }
    public boolean contentIntentOn() { return contentIntentOn; }

    /** 邀请链接：需要先连上一次拿到 Bot 的 client_id。 */
    public String inviteUrl() {
        if (botId.length() == 0) return "";
        // 权限：看频道+发消息+读历史+嵌入链接+附件+加反应
        return "https://discord.com/oauth2/authorize?client_id=" + botId
                + "&scope=bot&permissions=117824";
    }

    private void setState(boolean c, String text) {
        connected = c; statusText = text;
        listener.onState(c, text);
    }

    public synchronized void start(String botToken) {
        stopInternal();
        token = botToken == null ? "" : botToken.trim();
        if (token.length() == 0) {
            setState(false, "未填写 Bot Token");
            return;
        }
        wantRun = true;
        contentIntentOn = true;
        sessionId = ""; resumeUrl = ""; lastSeq = -1;
        final int gen = ++generation;
        setState(false, "正在连接 Discord…");
        new Thread(new Runnable() { public void run() { loop(gen); } },
                "discord").start();
    }

    public synchronized void stop() {
        stopInternal();
        setState(false, "未连接");
    }
    private void stopInternal() {
        wantRun = false;
        generation++;
        Core.WsConn c = conn; conn = null;
        if (c != null) c.close();
    }

    private void loop(int gen) {
        int backoff = 3000;
        while (wantRun && gen == generation) {
            boolean ready = false;
            try {
                if (botId.length() == 0) fetchSelf();
                String url = resumeUrl.length() > 0 && sessionId.length() > 0
                        ? resumeUrl : "wss://gateway.discord.gg/?v=10&encoding=json";
                ready = connectGateway(url, gen);
                backoff = 3000;
            } catch (Exception e) {
                if (!wantRun || gen != generation) break;
                String msg = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
                setState(false, "连接失败：" + Core.cut(msg, 120));
                listener.log("Discord 连接失败（中文提示：检查 Bot Token 是否填对、"
                        + "网络能否连 discord.com）：" + Core.cut(msg, 160));
            }
            if (!wantRun || gen != generation) break;
            // 带 Message Content Intent 连不上又没到 READY：
            // 多半是开发者后台没开该意图，降级重连（只处理 @ 和私聊）
            if (!ready && contentIntentOn && sessionId.length() == 0) {
                contentIntentOn = false;
                setState(false, "未开 Message Content Intent，降级重连（只处理 @ 和私聊）");
                listener.log("Discord：带消息内容意图连接被拒，已降级。"
                        + "想读普通频道消息，去开发者后台 Bot 页打开 "
                        + "MESSAGE CONTENT INTENT 后重启服务");
                continue;
            }
            setState(false, "已断开，" + (backoff / 1000) + " 秒后重连");
            try { Thread.sleep(backoff); } catch (InterruptedException ignored) {}
            backoff = Math.min(backoff * 2, 60000);
        }
        if (gen == generation) setState(false, wantRun ? statusText : "未连接");
    }

    private void fetchSelf() throws Exception {
        String resp = httpJson("GET", "https://discord.com/api/v10/users/@me",
                null, 15000);
        JSONObject o = new JSONObject(resp);
        botId = o.optString("id", "");
        botName = o.optString("username", "");
        if (botId.length() == 0)
            throw new Exception("Token 无效，拿不到 Bot 身份");
        listener.log("Discord Bot 身份已确认：" + botName);
    }

    /** 返回是否到达过 READY/RESUMED。 */
    private boolean connectGateway(String url, final int gen) throws Exception {
        URI u = new URI(url);
        boolean tls = "wss".equalsIgnoreCase(u.getScheme())
                || "https".equalsIgnoreCase(u.getScheme());
        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
        java.net.Socket sock;
        if (tls) {
            SSLSocket ss = (SSLSocket) SSLSocketFactory.getDefault()
                    .createSocket(u.getHost(), port);
            ss.startHandshake();
            sock = ss;
        } else {
            sock = new java.net.Socket(u.getHost(), port);
        }
        sock.setSoTimeout(0);
        InputStream in = sock.getInputStream();
        OutputStream out = sock.getOutputStream();
        String path = u.getPath() == null || u.getPath().length() == 0 ? "/" : u.getPath();
        if (u.getQuery() != null) path += "?" + u.getQuery();
        else if (!path.contains("v=")) path += "?v=10&encoding=json";
        String key = java.util.Base64.getEncoder().encodeToString(Core.randomBytes(16));
        String req = "GET " + path + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        out.write(req.getBytes("UTF-8")); out.flush();
        String head = Core.readHttpHead(in);
        if (!head.contains("101")) {
            try { sock.close(); } catch (Exception ignored) {}
            throw new Exception("Gateway WebSocket 握手失败：" + Core.cut(head, 120));
        }
        final Core.WsConn c = new Core.WsConn(sock, in, out, true);
        conn = c;
        boolean ready = false;
        Thread heartbeat = null;
        try {
            String msg;
            while (wantRun && gen == generation && (msg = c.readText()) != null) {
                JSONObject o = new JSONObject(msg);
                int op = o.optInt("op", -1);
                if (o.has("s") && !o.isNull("s")) lastSeq = o.optLong("s", lastSeq);
                if (op == 10) { // Hello
                    JSONObject d = o.optJSONObject("d");
                    final long interval = d == null ? 41250
                            : d.optLong("heartbeat_interval", 41250);
                    if (sessionId.length() > 0 && lastSeq >= 0) {
                        JSONObject rs = new JSONObject();
                        rs.put("op", 6);
                        JSONObject rd = new JSONObject();
                        rd.put("token", token);
                        rd.put("session_id", sessionId);
                        rd.put("seq", lastSeq);
                        rs.put("d", rd);
                        c.sendText(rs.toString());
                    } else {
                        JSONObject id = new JSONObject();
                        id.put("op", 2);
                        JSONObject dd = new JSONObject();
                        dd.put("token", token);
                        // GUILDS | GUILD_MESSAGES | DIRECT_MESSAGES
                        // | MESSAGE_CONTENT(特权，需后台开启)
                        int intents = (1 << 0) | (1 << 9) | (1 << 12);
                        if (contentIntentOn) intents |= (1 << 15);
                        dd.put("intents", intents);
                        JSONObject props = new JSONObject();
                        props.put("os", "android");
                        props.put("browser", "skybot");
                        props.put("device", "skybot");
                        dd.put("properties", props);
                        id.put("d", dd);
                        c.sendText(id.toString());
                    }
                    heartbeat = new Thread(new Runnable() { public void run() {
                        while (wantRun && gen == generation && conn == c) {
                            try { Thread.sleep(Math.max(5000, interval)); }
                            catch (InterruptedException e) { return; }
                            if (!wantRun || gen != generation || conn != c) return;
                            try {
                                JSONObject hb = new JSONObject();
                                hb.put("op", 1);
                                if (lastSeq >= 0) hb.put("d", lastSeq);
                                else hb.put("d", JSONObject.NULL);
                                c.sendText(hb.toString());
                            } catch (Exception ignored) {}
                        }
                    } }, "discord-hb");
                    heartbeat.setDaemon(true);
                    heartbeat.start();
                } else if (op == 0) {
                    String t = o.optString("t", "");
                    JSONObject d = o.optJSONObject("d");
                    if ("READY".equals(t) && d != null) {
                        ready = true;
                        sessionId = d.optString("session_id", "");
                        resumeUrl = d.optString("resume_gateway_url", "");
                        JSONObject user = d.optJSONObject("user");
                        if (user != null) {
                            botId = user.optString("id", botId);
                            botName = user.optString("username", botName);
                        }
                        setState(true, "已连接" + (botName.length() > 0
                                ? "（" + botName + "）" : "")
                                + (contentIntentOn ? "" : " · 未开消息内容意图，只处理 @ 和私聊"));
                        listener.log("Discord 已连接 READY");
                    } else if ("RESUMED".equals(t)) {
                        ready = true;
                        setState(true, "已连接（会话恢复）");
                    } else if (d != null && "MESSAGE_CREATE".equals(t)) {
                        handleMessage(d);
                    }
                } else if (op == 7) { // Reconnect
                    listener.log("Discord Gateway 要求重连");
                    break;
                } else if (op == 9) { // Invalid session
                    boolean resumable = o.optBoolean("d", false);
                    if (!resumable) { sessionId = ""; resumeUrl = ""; lastSeq = -1; }
                    listener.log("Discord 会话失效，重新鉴权");
                    break;
                }
            }
        } finally {
            if (heartbeat != null) heartbeat.interrupt();
            if (conn == c) conn = null;
            c.close();
            if (ready) listener.log("Discord Gateway 断开");
        }
        return ready;
    }

    private void handleMessage(JSONObject d) {
        JSONObject author = d.optJSONObject("author");
        if (author == null || author.optBoolean("bot", false)) return;
        String userId = author.optString("id", "");
        if (userId.equals(botId)) return;
        String content = d.optString("content", "").trim();
        boolean guild = d.has("guild_id") && !d.isNull("guild_id");
        boolean mentioned = false;
        JSONArray mentions = d.optJSONArray("mentions");
        if (mentions != null) {
            for (int i = 0; i < mentions.length(); i++) {
                JSONObject m = mentions.optJSONObject(i);
                if (m != null && botId.equals(m.optString("id", "")))
                    mentioned = true;
            }
        }
        content = content.replaceAll("<@!?" + botId + ">", "").trim();
        JSONArray atts = d.optJSONArray("attachments");
        if (atts != null && atts.length() > 0) {
            JSONObject a = atts.optJSONObject(0);
            if (a != null) {
                String ct = a.optString("content_type", "");
                String fn = a.optString("filename", "");
                String kind = ct.startsWith("image/") ? "image"
                        : (ct.startsWith("audio/") || fn.endsWith(".ogg")
                           || fn.endsWith(".mp3") || fn.endsWith(".wav")) ? "voice" : "";
                if (kind.length() > 0) {
                    listener.onMedia(guild, d.optString("channel_id", ""), userId,
                            d.optString("id", ""), content, mentioned || !guild,
                            kind, a.optString("url", ""), fn);
                    return;
                }
            }
        }
        if (content.length() == 0) return;
        listener.onMessage(guild, d.optString("channel_id", ""), userId,
                d.optString("id", ""), content, mentioned || !guild);
    }

    /** REST 回复到频道/私聊，超 2000 字自动分段。 */
    public boolean reply(String channelId, String msgId, String text) {
        if (channelId == null || channelId.length() == 0
                || text == null || text.length() == 0) return false;
        try {
            String rest = text;
            boolean first = true;
            while (rest.length() > 0) {
                String chunk = rest.length() > 1900 ? rest.substring(0, 1900) : rest;
                rest = rest.length() > 1900 ? rest.substring(1900) : "";
                JSONObject body = new JSONObject();
                body.put("content", chunk);
                if (first && msgId != null && msgId.length() > 0) {
                    JSONObject ref = new JSONObject();
                    ref.put("message_id", msgId);
                    body.put("message_reference", ref);
                }
                first = false;
                httpJson("POST", "https://discord.com/api/v10/channels/"
                        + channelId + "/messages", body.toString(), 15000);
            }
            return true;
        } catch (Exception e) {
            listener.log("Discord 回复失败（中文提示：检查 Bot 在该频道"
                    + "有没有发消息权限、Token 是否失效）："
                    + Core.cut(String.valueOf(e.getMessage()), 160));
            return false;
        }
    }

    /** multipart 发图片/语音附件。 */
    public boolean sendFile(String channelId, byte[] data, String filename, String caption) {
        try {
            String boundary = "skybot" + System.currentTimeMillis();
            HttpURLConnection c = (HttpURLConnection) new URL(
                    "https://discord.com/api/v10/channels/" + channelId + "/messages")
                    .openConnection();
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setConnectTimeout(30000); c.setReadTimeout(60000);
            c.setRequestProperty("Authorization", "Bot " + token);
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            OutputStream os = c.getOutputStream();
            JSONObject payload = new JSONObject();
            payload.put("content", caption == null ? "" : caption);
            AiMedia.writePart(os, boundary, "payload_json", payload.toString());
            os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\""
                    + filename + "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                    .getBytes("UTF-8"));
            os.write(data); os.write("\r\n".getBytes("UTF-8"));
            os.write(("--" + boundary + "--\r\n").getBytes("UTF-8")); os.close();
            int code = c.getResponseCode();
            if (code >= 400) throw new java.io.IOException("HTTP " + code);
            return true;
        } catch (Exception e) {
            listener.log("Discord 发附件失败：" + Core.cut(String.valueOf(e.getMessage()), 140));
            return false;
        }
    }

    private String httpJson(String method, String url, String body,
                            int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("User-Agent", "DiscordBot (SkyBot, 0.2.3-test)");
        c.setRequestProperty("Authorization", "Bot " + token);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8")); os.close();
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) throw new java.io.IOException("HTTP " + code);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        String s = bos.toString("UTF-8");
        if (code == 401) throw new java.io.IOException(
                "HTTP 401 Token 无效（中文提示：去开发者后台重置 Bot Token 再填）");
        if (code == 403) throw new java.io.IOException(
                "HTTP 403 没权限（中文提示：检查 Bot 邀请权限和频道权限）");
        if (code >= 400) throw new java.io.IOException("HTTP " + code + " " + Core.cut(s, 200));
        return s;
    }
}
