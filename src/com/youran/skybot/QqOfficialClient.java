package com.youran.skybot;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * QQ 官方 Bot（QQ 开放平台）客户端，公开协议实现：
 * 1) POST https://bots.qq.com/app/getAppAccessToken {appId, clientSecret}
 *    -> {access_token, expires_in}，之后 REST 请求带 Authorization: QQBot <token>。
 * 2) GET {apiBase}/gateway -> {url}，连 wss 网关：op10 Hello 后发 op2 Identify
 *    （intents 含 GROUP_AND_C2C=1<<25、PUBLIC_GUILD_MESSAGES=1<<30），
 *    按 heartbeat_interval 发 op1 心跳，op0 事件里收
 *    GROUP_AT_MESSAGE_CREATE（群里 @机器人）与 C2C_MESSAGE_CREATE（私聊）。
 * 3) 回复走 REST：POST {apiBase}/v2/groups/{group_openid}/messages 或
 *    /v2/users/{user_openid}/messages，body {content, msg_type:0, msg_id}。
 *    官方是被动回复：必须带入站消息的 msg_id，且有时间窗/条数限制。
 *
 * AppSecret 只在本机保存、只发给腾讯官方接口，绝不写日志。
 * 限制（写给用户看）：手动接入要在 QQ 开放平台把本机出口 IP 加进
 * IP 白名单（手机网络出口 IP 会变，这是官方限制）；机器人只能被拉进
 * 自己是群主的群（或按开放平台审核范围）；群里必须 @ 它才触发。
 * 扫码一键创建没有可靠公开协议，本 App 不假装扫码，引导手动填写。
 */
public class QqOfficialClient {
    public interface Listener {
        void onState(boolean connected, String text);
        void onMessage(boolean group, String groupOpenId, String userOpenId,
                       String msgId, String content);
        void log(String s);
    }

    private final Listener listener;
    private volatile boolean wantRun = false;
    private volatile boolean connected = false;
    private volatile String statusText = "未连接";
    private volatile Core.WsConn conn = null;
    private volatile String accessToken = "";
    private volatile long tokenExpireAt = 0;
    private String appId = "", appSecret = "", apiBase = "https://api.sgroup.qq.com";
    private volatile long lastSeq = 0;
    private volatile int generation = 0;

    public QqOfficialClient(Listener l) { listener = l; }

    public boolean isConnected() { return connected; }
    public String statusText() { return statusText; }

    private void setState(boolean c, String text) {
        connected = c; statusText = text;
        listener.onState(c, text);
    }

    public synchronized void start(String appId, String appSecret, boolean sandbox) {
        stopInternal();
        this.appId = appId == null ? "" : appId.trim();
        this.appSecret = appSecret == null ? "" : appSecret.trim();
        this.apiBase = sandbox ? "https://sandbox.api.sgroup.qq.com"
                               : "https://api.sgroup.qq.com";
        if (this.appId.length() == 0 || this.appSecret.length() == 0) {
            setState(false, "未填写 AppID / AppSecret");
            return;
        }
        wantRun = true;
        final int gen = ++generation;
        setState(false, "正在连接 QQ 官方 Bot…");
        new Thread(new Runnable() { public void run() { loop(gen); } }, "qq-official").start();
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
        accessToken = ""; tokenExpireAt = 0;
    }

    private void loop(int gen) {
        int backoff = 3000;
        while (wantRun && gen == generation) {
            try {
                ensureToken();
                String gw = fetchGateway();
                connectGateway(gw, gen);
                backoff = 3000;
            } catch (Exception e) {
                if (!wantRun || gen != generation) break;
                String msg = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
                setState(false, "连接失败：" + Core.cut(msg, 120));
                listener.log("QQ官方Bot 连接失败（中文提示：检查 AppID/AppSecret、IP 白名单、"
                        + "开放平台是否开通单聊/群聊能力）：" + Core.cut(msg, 160));
            }
            if (!wantRun || gen != generation) break;
            setState(false, "已断开，" + (backoff / 1000) + " 秒后重连");
            try { Thread.sleep(backoff); } catch (InterruptedException ignored) {}
            backoff = Math.min(backoff * 2, 60000);
        }
        if (gen == generation) setState(false, wantRun ? statusText : "未连接");
    }

    private synchronized void ensureToken() throws Exception {
        if (accessToken.length() > 0 && System.currentTimeMillis() < tokenExpireAt - 60000)
            return;
        JSONObject body = new JSONObject();
        body.put("appId", appId);
        body.put("clientSecret", appSecret);
        String resp = httpJson("POST", "https://bots.qq.com/app/getAppAccessToken",
                body.toString(), null, 15000);
        JSONObject o = new JSONObject(resp);
        String tok = o.optString("access_token", "");
        if (tok.length() == 0)
            throw new Exception("获取 access_token 失败：" + Core.cut(resp, 160));
        accessToken = tok;
        long expires = o.optLong("expires_in", 7200);
        tokenExpireAt = System.currentTimeMillis() + expires * 1000L;
        listener.log("QQ官方Bot access_token 已获取（有效期约 " + expires + " 秒）");
    }

    private String fetchGateway() throws Exception {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Authorization", "QQBot " + accessToken);
        String resp = httpJson("GET", apiBase + "/gateway", null, h, 15000);
        JSONObject o = new JSONObject(resp);
        String url = o.optString("url", "");
        if (url.length() == 0)
            throw new Exception("获取网关地址失败：" + Core.cut(resp, 160));
        return url;
    }

    private void connectGateway(String url, final int gen) throws Exception {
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
        String key = java.util.Base64.getEncoder().encodeToString(Core.randomBytes(16));
        String req = "GET " + path + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
        out.write(req.getBytes("UTF-8")); out.flush();
        String head = Core.readHttpHead(in);
        if (!head.contains("101")) {
            try { sock.close(); } catch (Exception ignored) {}
            throw new Exception("网关 WebSocket 握手失败：" + Core.cut(head, 120));
        }
        final Core.WsConn c = new Core.WsConn(sock, in, out, true);
        conn = c;
        listener.log("QQ官方Bot 网关已连上，等待鉴权");
        boolean identified = false;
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
                    JSONObject id = new JSONObject();
                    id.put("op", 2);
                    JSONObject dd = new JSONObject();
                    dd.put("token", "QQBot " + accessToken);
                    dd.put("intents", (1 << 25) | (1 << 30));
                    dd.put("shard", new org.json.JSONArray("[0,1]"));
                    JSONObject props = new JSONObject();
                    props.put("$os", "android");
                    props.put("$browser", "skybot");
                    props.put("$device", "skybot");
                    dd.put("properties", props);
                    id.put("d", dd);
                    c.sendText(id.toString());
                    heartbeat = new Thread(new Runnable() { public void run() {
                        while (wantRun && gen == generation && conn == c) {
                            try { Thread.sleep(Math.max(5000, interval)); }
                            catch (InterruptedException e) { return; }
                            if (!wantRun || gen != generation || conn != c) return;
                            try {
                                JSONObject hb = new JSONObject();
                                hb.put("op", 1);
                                hb.put("d", lastSeq);
                                c.sendText(hb.toString());
                            } catch (Exception ignored) {}
                        }
                    } }, "qq-official-hb");
                    heartbeat.setDaemon(true);
                    heartbeat.start();
                } else if (op == 0) {
                    String t = o.optString("t", "");
                    JSONObject d = o.optJSONObject("d");
                    if ("READY".equals(t)) {
                        identified = true;
                        setState(true, "已连接（群聊 @ 触发，私聊可直接发）");
                        listener.log("QQ官方Bot 已连接 READY");
                    } else if ("RESUMED".equals(t)) {
                        identified = true;
                        setState(true, "已连接（会话恢复）");
                    } else if (d != null && "GROUP_AT_MESSAGE_CREATE".equals(t)) {
                        String content = d.optString("content", "").trim();
                        JSONObject author = d.optJSONObject("author");
                        String user = author == null ? ""
                                : author.optString("member_openid",
                                        author.optString("user_openid", ""));
                        listener.onMessage(true, d.optString("group_openid", ""),
                                user, d.optString("id", ""), stripMention(content));
                    } else if (d != null && "C2C_MESSAGE_CREATE".equals(t)) {
                        String content = d.optString("content", "").trim();
                        JSONObject author = d.optJSONObject("author");
                        String user = author == null ? ""
                                : author.optString("user_openid", "");
                        listener.onMessage(false, "", user,
                                d.optString("id", ""), content);
                    }
                } else if (op == 7) { // Reconnect
                    listener.log("QQ官方Bot 网关要求重连");
                    break;
                } else if (op == 9) { // Invalid session
                    throw new Exception("网关鉴权被拒（op9）：可能没开通单聊/群聊能力，"
                            + "或 IP 不在开放平台白名单");
                }
            }
        } finally {
            if (heartbeat != null) heartbeat.interrupt();
            if (conn == c) conn = null;
            c.close();
            if (identified) listener.log("QQ官方Bot 网关断开");
        }
    }

    static String stripMention(String s) {
        // 群 @ 消息内容常带 <@!123> 或 <@123> 前缀
        return s.replaceAll("^\\s*<@!?[^>]+>\\s*", "").trim();
    }

    /** 被动回复：必须带入站 msg_id。返回是否发送成功。 */
    public boolean reply(boolean group, String groupOpenId, String userOpenId,
                         String msgId, String text) {
        try {
            ensureToken();
            String target = group ? groupOpenId : userOpenId;
            if (target == null || target.length() == 0) return false;
            String url = apiBase + (group ? "/v2/groups/" : "/v2/users/")
                    + URLEncoder.encode(target, "UTF-8") + "/messages";
            JSONObject body = new JSONObject();
            body.put("content", text);
            body.put("msg_type", 0);
            if (msgId != null && msgId.length() > 0) body.put("msg_id", msgId);
            body.put("msg_seq", (int) (System.currentTimeMillis() % 100000));
            Map<String, String> h = new HashMap<String, String>();
            h.put("Authorization", "QQBot " + accessToken);
            h.put("X-Union-Appid", appId);
            httpJson("POST", url, body.toString(), h, 15000);
            return true;
        } catch (Exception e) {
            listener.log("QQ官方Bot 回复失败（中文提示：被动回复有时间窗，"
                    + "或 IP 白名单/权限问题）：" + Core.cut(String.valueOf(e.getMessage()), 160));
            return false;
        }
    }

    private String httpJson(String method, String url, String body,
                            Map<String, String> headers, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("User-Agent", "SkyBot/0.2.5-test");
        if (headers != null)
            for (Map.Entry<String, String> e : headers.entrySet())
                c.setRequestProperty(e.getKey(), e.getValue());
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
        if (code >= 400) throw new java.io.IOException("HTTP " + code + " " + Core.cut(s, 200));
        return s;
    }
}
