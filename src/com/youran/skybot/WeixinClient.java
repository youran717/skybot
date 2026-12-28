package com.youran.skybot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 微信 ClawBot 个人微信扫码连接客户端（腾讯官方 openclaw-weixin / iLink 协议）。
 *
 * 协议细节核对自 AstrBot 官方文档与腾讯官方 npm 包
 * @tencent-weixin/openclaw-weixin 2.4.10 公开源码（MIT）：
 * - 申请二维码 POST ilink/bot/get_bot_qrcode?bot_type=3，body {local_token_list}
 * - 轮询状态 GET ilink/bot/get_qrcode_status?qrcode=...[&verify_code=...]
 * - 长轮询收消息 POST ilink/bot/getupdates {get_updates_buf, base_info}
 * - 回复 POST ilink/bot/sendmessage {msg:{...context_token}, base_info}
 * - 生命周期 POST ilink/bot/msg/notifystart / notifystop
 * - 输入状态 POST ilink/bot/getconfig + ilink/bot/sendtyping
 * 本类为独立实现，未复制官方包代码。token 只保存在 App 私有存储，
 * 不显示、不写日志、不导出。
 */
public class WeixinClient {
    public static final String ST_DISCONNECTED = "disconnected";
    public static final String ST_WAITING = "waiting";
    public static final String ST_SCANNED = "scanned";
    public static final String ST_NEED_VERIFY = "need_verify";
    public static final String ST_CONNECTED = "connected";
    public static final String ST_EXPIRED = "expired";
    public static final String ST_STALE = "stale";
    public static final String ST_FAILED = "failed";

    static final String FIXED_BASE = "https://ilinkai.weixin.qq.com";
    static final String BOT_TYPE = "3";
    static final String CHANNEL_VERSION = "2.4.10";
    static final int CLIENT_VERSION = (2 << 16) | (4 << 8) | 10; // 2.4.10 -> 0x00MMNNPP
    static final int QR_POLL_TIMEOUT_MS = 35000;
    static final int DEFAULT_LONG_POLL_MS = 35000;
    static final int API_TIMEOUT_MS = 15000;
    static final int MAX_QR_REFRESH = 3;
    static final int STALE_ERRCODE = -14;

    public static final String K_TOKEN = "wx_token";
    public static final String K_ACCOUNT = "wx_account_id";
    public static final String K_BASE = "wx_base_url";
    public static final String K_USER = "wx_user_id";
    public static final String K_CURSOR = "wx_get_updates_buf";

    public interface Transport {
        String post(String url, JSONObject body, String token, int timeoutMs) throws Exception;
        String get(String url, int timeoutMs) throws Exception;
        void cancelActive();
    }

    public interface Storage {
        String get(String key, String def);
        void put(String key, String value);
        void remove(String key);
        /** 清除全部微信登录态（含 context_token 缓存）。 */
        void clearLogin();
    }

    public interface Listener {
        void onState(String state, String text);
        /** kind: 1文本 3语音转写 2图片 4文件 5视频 0其他。text 为文本/转写内容。 */
        void onMessage(String senderId, String text, String contextToken, int kind);
        void log(String s);
    }

    private final Transport transport;
    private final Storage storage;
    private final Listener listener;
    private final AtomicInteger generation = new AtomicInteger(0);
    private final ExecutorService inboundExec = Executors.newSingleThreadExecutor();
    private volatile String state = ST_DISCONNECTED;
    private volatile String stateText = "未连接";
    private volatile String qrContent = "";
    private volatile String pendingVerifyCode = null;
    private volatile boolean monitorRunning = false;
    private volatile long lastPollOkAt = 0;

    public WeixinClient(Transport transport, Storage storage, Listener listener) {
        this.transport = transport;
        this.storage = storage;
        this.listener = listener;
    }

    public String state() { return state; }
    public String stateText() { return stateText; }
    public String qrContent() { return qrContent; }
    public boolean isConnected() { return ST_CONNECTED.equals(state); }
    public boolean hasLogin() { return storage.get(K_TOKEN, "").length() > 0; }
    public long lastPollOkAt() { return lastPollOkAt; }

    private void setState(String s, String text) {
        state = s; stateText = text;
        listener.onState(s, text);
    }

    /** 服务启动时：已有登录态则直接恢复长轮询，不必重扫。 */
    public synchronized void startIfLoggedIn() {
        if (hasLogin() && !monitorRunning) {
            listener.log("微信已有登录态，恢复长轮询（不用重新扫码）");
            startMonitor(generation.incrementAndGet());
        } else if (!hasLogin() && ST_DISCONNECTED.equals(state)) {
            setState(ST_DISCONNECTED, "未连接，点「连接微信」扫码");
        }
    }

    /** 点「连接微信 / 重新扫码 / 刷新二维码」。 */
    public synchronized void connect() {
        if (isConnected() && monitorRunning) {
            setState(ST_CONNECTED, "已连接（微信 ClawBot）");
            return;
        }
        final int gen = generation.incrementAndGet();
        pendingVerifyCode = null;
        qrContent = "";
        setState(ST_WAITING, "正在向微信申请二维码…");
        new Thread(new Runnable() { public void run() { qrFlow(gen); } }, "wx-qr").start();
    }

    public void submitVerifyCode(String code) {
        String c = code == null ? "" : code.trim();
        if (c.length() == 0) return;
        pendingVerifyCode = c;
        setState(ST_SCANNED, "已提交数字验证码，正在验证…");
        transport.cancelActive(); // 打断当前长轮询，立即带验证码再问一次
    }

    /** 断开：停止轮询并清除本地登录态。 */
    public synchronized void disconnect() {
        generation.incrementAndGet();
        monitorRunning = false;
        pendingVerifyCode = null;
        qrContent = "";
        final String token = storage.get(K_TOKEN, "");
        final String base = baseUrl();
        storage.clearLogin();
        transport.cancelActive();
        setState(ST_DISCONNECTED, "已断开，本地登录态已清除");
        listener.log("微信已断开，本地登录态已清除");
        if (token.length() > 0) {
            new Thread(new Runnable() { public void run() {
                try { notifyLifecycle(base, token, false); } catch (Exception ignored) {}
            } }, "wx-notifystop").start();
        }
    }

    /** 服务停止/重启时停轮询但保留登录态。 */
    public synchronized void stopKeepingLogin() {
        generation.incrementAndGet();
        monitorRunning = false;
        transport.cancelActive();
        final String token = storage.get(K_TOKEN, "");
        final String base = baseUrl();
        if (token.length() > 0) {
            new Thread(new Runnable() { public void run() {
                try { notifyLifecycle(base, token, false); } catch (Exception ignored) {}
            } }, "wx-notifystop").start();
        }
        if (!ST_DISCONNECTED.equals(state)) setState(ST_DISCONNECTED, "服务已停止");
    }

    private String baseUrl() {
        String b = storage.get(K_BASE, "").trim();
        if (b.startsWith("https://")) {
            while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
            return b;
        }
        return FIXED_BASE;
    }

    private JSONObject baseInfo() throws Exception {
        JSONObject o = new JSONObject();
        o.put("channel_version", CHANNEL_VERSION);
        o.put("bot_agent", "SkyBot/2.0");
        return o;
    }

    // ---------------- 二维码登录 ----------------
    private void qrFlow(int gen) {
        int refresh = 0;
        String pollBase = FIXED_BASE;
        try {
            while (gen == generation.get()) {
                JSONObject qr = fetchQrCode();
                if (gen != generation.get()) return;
                String qrcode = qr.optString("qrcode", "");
                String img = qr.optString("qrcode_img_content", "");
                if (qrcode.length() == 0 || img.length() == 0) {
                    setState(ST_FAILED, "连接失败：微信没有返回二维码，请重试");
                    listener.log("微信申请二维码失败：返回缺少 qrcode/qrcode_img_content");
                    return;
                }
                qrContent = img;
                pollBase = FIXED_BASE;
                setState(ST_WAITING, "请用微信扫描二维码，并在微信里确认连接");
                listener.log("微信二维码已生成，等待扫码");

                boolean needRefresh = false;
                while (gen == generation.get() && !needRefresh) {
                    JSONObject st;
                    try {
                        st = pollQrStatus(pollBase, qrcode, pendingVerifyCode);
                    } catch (Exception e) {
                        if (gen != generation.get()) return;
                        if (pendingVerifyCode != null) continue; // 提交验证码打断轮询，立即重试
                        listener.log("微信扫码状态查询失败，继续等待：" + e.getMessage());
                        sleep(2000);
                        continue;
                    }
                    if (gen != generation.get()) return;
                    String status = st.optString("status", "wait");
                    if ("wait".equals(status)) {
                        // 继续长轮询
                    } else if ("scaned".equals(status)) {
                        if (pendingVerifyCode != null) pendingVerifyCode = null;
                        setState(ST_SCANNED, "已扫码，请在微信里确认连接");
                    } else if ("need_verifycode".equals(status)) {
                        boolean retry = pendingVerifyCode != null;
                        pendingVerifyCode = null;
                        setState(ST_NEED_VERIFY, retry
                            ? "数字不对，请重新输入微信里显示的数字"
                            : "请输入微信里显示的数字验证码");
                        // 等用户输入；submitVerifyCode 会打断下一次轮询
                        while (gen == generation.get() && pendingVerifyCode == null) sleep(300);
                    } else if ("scaned_but_redirect".equals(status)) {
                        String host = st.optString("redirect_host", "");
                        if (host.matches("[A-Za-z0-9._-]+")) {
                            pollBase = "https://" + host;
                            listener.log("微信扫码已重定向到就近节点，继续等待确认");
                        }
                        setState(ST_SCANNED, "已扫码，请在微信里确认连接");
                    } else if ("expired".equals(status) || "verify_code_blocked".equals(status)) {
                        refresh++;
                        pendingVerifyCode = null;
                        if (refresh > MAX_QR_REFRESH) {
                            qrContent = "";
                            setState(ST_EXPIRED, "二维码多次失效，请点「刷新二维码」再试");
                            listener.log("微信二维码多次失效，连接流程已停止");
                            return;
                        }
                        setState(ST_WAITING, "二维码已过期，正在刷新…");
                        listener.log("微信二维码过期，自动刷新（" + refresh + "/" + MAX_QR_REFRESH + "）");
                        needRefresh = true;
                    } else if ("binded_redirect".equals(status)) {
                        qrContent = "";
                        if (hasLogin()) {
                            listener.log("微信提示已绑定本机已有登录态，直接恢复连接");
                            startMonitor(generation.incrementAndGet());
                        } else {
                            setState(ST_FAILED,
                                "这个微信已绑定过其他实例，微信没有发新登录态。请先在微信 ClawBot 插件里解除原绑定，再回来扫码");
                            listener.log("微信扫码返回已绑定（binded_redirect），本地无登录态，无法接管");
                        }
                        return;
                    } else if ("confirmed".equals(status)) {
                        String token = st.optString("bot_token", "");
                        String account = st.optString("ilink_bot_id", "");
                        if (token.length() == 0 || account.length() == 0) {
                            setState(ST_FAILED, "连接失败：微信确认了但没返回登录态，请重新扫码");
                            listener.log("微信扫码已确认但返回缺少 bot_token/ilink_bot_id");
                            return;
                        }
                        String oldAccount = storage.get(K_ACCOUNT, "");
                        if (oldAccount.length() > 0 && !oldAccount.equals(account)) {
                            storage.clearLogin(); // 换账号：清旧游标与 context_token
                        }
                        storage.put(K_TOKEN, token);
                        storage.put(K_ACCOUNT, account);
                        String base = st.optString("baseurl", "");
                        storage.put(K_BASE, base.startsWith("https://") ? base : FIXED_BASE);
                        String user = st.optString("ilink_user_id", "");
                        if (user.length() > 0) storage.put(K_USER, user);
                        qrContent = "";
                        pendingVerifyCode = null;
                        listener.log("微信扫码连接成功，登录态已保存在本机");
                        startMonitor(generation.incrementAndGet());
                        return;
                    } else {
                        listener.log("微信扫码状态未知（" + status + "），继续等待");
                    }
                    sleep(1000);
                }
            }
        } catch (Exception e) {
            if (gen != generation.get()) return;
            setState(ST_FAILED, "连接失败：申请二维码出错，请检查网络后重试（" + e.getMessage() + "）");
            listener.log("微信申请二维码失败：" + e.getMessage());
        }
    }

    JSONObject fetchQrCode() throws Exception {
        JSONObject body = new JSONObject();
        JSONArray list = new JSONArray();
        String existing = storage.get(K_TOKEN, "");
        if (existing.length() > 0) list.put(existing); // 官方做法：带本地 token 识别已绑定
        body.put("local_token_list", list);
        String raw = transport.post(FIXED_BASE + "/ilink/bot/get_bot_qrcode?bot_type=" + BOT_TYPE,
            body, null, API_TIMEOUT_MS);
        return new JSONObject(raw);
    }

    JSONObject pollQrStatus(String pollBase, String qrcode, String verifyCode) throws Exception {
        String url = pollBase + "/ilink/bot/get_qrcode_status?qrcode="
            + URLEncoder.encode(qrcode, "UTF-8");
        if (verifyCode != null && verifyCode.length() > 0) {
            url += "&verify_code=" + URLEncoder.encode(verifyCode, "UTF-8");
        }
        try {
            return new JSONObject(transport.get(url, QR_POLL_TIMEOUT_MS + 5000));
        } catch (SocketTimeoutException e) {
            JSONObject o = new JSONObject(); o.put("status", "wait"); return o;
        }
    }

    // ---------------- 长轮询收消息 ----------------
    private synchronized void startMonitor(final int gen) {
        monitorRunning = true;
        setState(ST_CONNECTED, "已连接（微信 ClawBot），长轮询收消息中");
        new Thread(new Runnable() { public void run() { monitorLoop(gen); } }, "wx-monitor").start();
    }

    private void monitorLoop(int gen) {
        String token = storage.get(K_TOKEN, "");
        String base = baseUrl();
        try { notifyLifecycle(base, token, true); }
        catch (Exception e) { listener.log("微信 notifystart 失败（不影响收消息）：" + e.getMessage()); }
        int nextTimeout = DEFAULT_LONG_POLL_MS;
        int failures = 0;
        while (gen == generation.get() && monitorRunning) {
            try {
                JSONObject body = new JSONObject();
                body.put("get_updates_buf", storage.get(K_CURSOR, ""));
                body.put("base_info", baseInfo());
                String raw;
                try {
                    raw = transport.post(base + "/ilink/bot/getupdates", body, token, nextTimeout + 10000);
                } catch (SocketTimeoutException e) {
                    continue; // 长轮询超时是正常空轮询
                }
                if (gen != generation.get()) return;
                JSONObject resp = new JSONObject(raw);
                int lp = resp.optInt("longpolling_timeout_ms", 0);
                if (lp > 0) nextTimeout = Math.max(5000, Math.min(60000, lp));
                int ret = resp.optInt("ret", 0);
                int errcode = resp.optInt("errcode", 0);
                if (ret == STALE_ERRCODE || errcode == STALE_ERRCODE) {
                    monitorRunning = false;
                    setState(ST_STALE, "微信登录已失效，请点「重新扫码」连接");
                    listener.log("微信登录失效（errcode -14），已停止长轮询，请重新扫码");
                    return;
                }
                if (ret != 0 || errcode != 0) {
                    failures++;
                    listener.log("微信收消息接口报错 ret=" + ret + " errcode=" + errcode
                        + "，稍后重试（" + failures + "/3）");
                    if (failures >= 3) { failures = 0; sleep(30000); } else sleep(2000);
                    continue;
                }
                failures = 0;
                lastPollOkAt = System.currentTimeMillis();
                if (!isConnected()) setState(ST_CONNECTED, "已连接（微信 ClawBot），长轮询收消息中");
                String cursor = resp.optString("get_updates_buf", "");
                if (cursor.length() > 0) storage.put(K_CURSOR, cursor);
                JSONArray msgs = resp.optJSONArray("msgs");
                if (msgs != null) {
                    for (int i = 0; i < msgs.length(); i++) {
                        JSONObject m = msgs.optJSONObject(i);
                        if (m != null) handleInbound(m);
                    }
                }
            } catch (Exception e) {
                if (gen != generation.get() || !monitorRunning) return;
                failures++;
                listener.log("微信长轮询失败，稍后重试（" + failures + "/3）：" + e.getMessage());
                if (isConnected()) setState(ST_CONNECTED, "已连接，网络中断重试中…");
                if (failures >= 3) { failures = 0; sleep(30000); } else sleep(2000);
            }
        }
    }

    /** 解析一条入站消息并交给监听者。返回是否已分发（供测试）。 */
    boolean handleInbound(JSONObject msg) {
        int messageType = msg.optInt("message_type", 1);
        if (messageType == 2) return false; // 机器人自己发的，不回环
        final String from = msg.optString("from_user_id", "");
        if (from.length() == 0) return false;
        String owner = storage.get(K_USER, "");
        if (owner.length() > 0 && !owner.equals(from)) {
            listener.log("微信收到非绑定账号消息，已忽略");
            return false;
        }
        final String contextToken = msg.optString("context_token", "");
        JSONArray items = msg.optJSONArray("item_list");
        String text = "";
        int kind = 0;
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                int type = item.optInt("type", 0);
                if (type == 1) {
                    JSONObject t = item.optJSONObject("text_item");
                    if (t != null && t.optString("text", "").length() > 0) {
                        text = t.optString("text"); kind = 1; break;
                    }
                } else if (type == 3) {
                    JSONObject v = item.optJSONObject("voice_item");
                    if (v != null && v.optString("text", "").length() > 0) {
                        text = v.optString("text"); kind = 3; break;
                    }
                    kind = 3;
                } else if (type == 2 || type == 4 || type == 5) {
                    kind = type;
                }
            }
        }
        final String fText = text;
        final int fKind = kind;
        inboundExec.execute(new Runnable() { public void run() {
            try { listener.onMessage(from, fText, contextToken, fKind); }
            catch (Exception e) { listener.log("微信消息处理失败：" + e.getMessage()); }
        }});
        return true;
    }

    // ---------------- 发送 ----------------
    /** 用入站 context_token 回复文本。长文本分段发送。 */
    public void sendText(String toUserId, String contextToken, String text) throws Exception {
        String token = storage.get(K_TOKEN, "");
        if (token.length() == 0) throw new IOException("微信未连接，无法发送");
        String base = baseUrl();
        String rest = text == null ? "" : text;
        if (rest.length() == 0) return;
        while (rest.length() > 0) {
            String chunk = rest.length() > 2000 ? rest.substring(0, 2000) : rest;
            rest = rest.length() > 2000 ? rest.substring(2000) : "";
            JSONObject item = new JSONObject();
            item.put("type", 1);
            JSONObject ti = new JSONObject(); ti.put("text", chunk);
            item.put("text_item", ti);
            JSONArray items = new JSONArray(); items.put(item);
            JSONObject msg = new JSONObject();
            msg.put("from_user_id", "");
            msg.put("to_user_id", toUserId);
            msg.put("client_id", "skybot-" + UUID.randomUUID().toString());
            msg.put("message_type", 2);
            msg.put("message_state", 2);
            msg.put("item_list", items);
            if (contextToken != null && contextToken.length() > 0) {
                msg.put("context_token", contextToken);
            }
            JSONObject body = new JSONObject();
            body.put("msg", msg);
            body.put("base_info", baseInfo());
            String raw = transport.post(base + "/ilink/bot/sendmessage", body, token, API_TIMEOUT_MS);
            JSONObject resp = new JSONObject(raw);
            int ret = resp.optInt("ret", 0);
            if (ret != 0) {
                throw new IOException("微信发送失败 ret=" + ret + " "
                    + resp.optString("errmsg", ""));
            }
        }
    }

    /** 输入状态（尽力而为，失败不影响回复）。status: 1正在输入 2取消。 */
    public void sendTyping(String toUserId, String contextToken, int status) {
        try {
            String token = storage.get(K_TOKEN, "");
            if (token.length() == 0) return;
            String base = baseUrl();
            JSONObject cfgBody = new JSONObject();
            cfgBody.put("ilink_user_id", toUserId);
            if (contextToken != null && contextToken.length() > 0) {
                cfgBody.put("context_token", contextToken);
            }
            cfgBody.put("base_info", baseInfo());
            JSONObject cfg = new JSONObject(transport.post(
                base + "/ilink/bot/getconfig", cfgBody, token, 10000));
            String ticket = cfg.optString("typing_ticket", "");
            if (ticket.length() == 0) return;
            JSONObject body = new JSONObject();
            body.put("ilink_user_id", toUserId);
            body.put("typing_ticket", ticket);
            body.put("status", status);
            body.put("base_info", baseInfo());
            transport.post(base + "/ilink/bot/sendtyping", body, token, 10000);
        } catch (Exception ignored) {}
    }

    private void notifyLifecycle(String base, String token, boolean start) throws Exception {
        if (token == null || token.length() == 0) return;
        JSONObject body = new JSONObject();
        body.put("base_info", baseInfo());
        transport.post(base + "/ilink/bot/msg/" + (start ? "notifystart" : "notifystop"),
            body, token, 10000);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    /** 真实 HTTP 传输：请求头按官方包实现。 */
    public static class HttpTransport implements Transport {
        private volatile HttpURLConnection active;

        private void commonHeaders(HttpURLConnection c) {
            c.setRequestProperty("iLink-App-Id", "bot");
            c.setRequestProperty("iLink-App-ClientVersion", String.valueOf(CLIENT_VERSION));
        }

        public String post(String url, JSONObject body, String token, int timeoutMs) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            active = c;
            try {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(15000);
                c.setReadTimeout(timeoutMs);
                c.setRequestProperty("Content-Type", "application/json");
                c.setRequestProperty("AuthorizationType", "ilink_bot_token");
                c.setRequestProperty("X-WECHAT-UIN", randomUin());
                commonHeaders(c);
                if (token != null && token.trim().length() > 0) {
                    c.setRequestProperty("Authorization", "Bearer " + token.trim());
                }
                OutputStream os = c.getOutputStream();
                os.write(body.toString().getBytes("UTF-8"));
                os.close();
                return read(c);
            } finally {
                if (active == c) active = null;
                c.disconnect();
            }
        }

        public String get(String url, int timeoutMs) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            active = c;
            try {
                c.setRequestMethod("GET");
                c.setConnectTimeout(15000);
                c.setReadTimeout(timeoutMs);
                commonHeaders(c);
                return read(c);
            } finally {
                if (active == c) active = null;
                c.disconnect();
            }
        }

        public void cancelActive() {
            HttpURLConnection c = active;
            if (c != null) c.disconnect();
        }

        private String read(HttpURLConnection c) throws Exception {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) throw new IOException("HTTP " + code);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            String s = bos.toString("UTF-8");
            if (code >= 400) throw new IOException("HTTP " + code);
            return s;
        }

        private static String randomUin() {
            long v = new SecureRandom().nextInt() & 0xffffffffL;
            return Base64.getEncoder().encodeToString(String.valueOf(v).getBytes());
        }
    }
}
