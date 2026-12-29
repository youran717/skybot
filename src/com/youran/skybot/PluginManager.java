package com.youran.skybot;

import android.content.Context;
import android.content.SharedPreferences;

import com.youran.skybot.api.MessageEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Python 外部插件管理：安装（本地 zip 导入 / GitHub topic 市场 / 仓库链接 /
 * index.json 清单）、启停删除、异常隔离。
 *
 * 插件格式：zip 包内 plugin.json + main.py（entry 可改名）。
 * 命名规范：仓库名 skybot-plugin-xxxx（全小写连字符）并加 Topic skybot-plugin，
 * 市场靠 topic + 仓库名格式检测；插件包 skybot-plugin-xxxx-版本号.zip；
 * plugin.json 的 id 为 xxxx，name 写中文显示名。不符合规范只中文提示、
 * 用户确认后仍可安装，不硬拦自用插件。
 *
 * 运行方式：App 内嵌官方 CPython 3.14（arm64）解释器，插件跑在独立进程的
 * 宿主脚本（assets/skybot_host.py）里，stdin/stdout 一行一个 JSON 通信。
 * 插件报错只记日志，执行超时直接杀进程重启，不崩 App。
 * 插件等于在本机运行代码，权限只是声明与提示，不是安全沙箱。
 * 下载只走 HTTPS；清单/市场提供 SHA256 时必须校验通过。
 */
public class PluginManager {
    public static final String[] KNOWN_PERMISSIONS = {
        "message.receive", "message.reply", "log", "config", "network", "file", "ai"
    };
    static final long MAX_PLUGIN_BYTES = 20L * 1024 * 1024;
    static final int API_VERSION = 1;
    static final String RUNTIME_VERSION = "3.14.2-2";
    static final long DISPATCH_TIMEOUT_MS = 10000;
    static final long LOAD_TIMEOUT_MS = 30000;

    public static class PluginInfo {
        public String id = "", name = "", version = "", author = "", description = "";
        public String entry = "main.py", repo = "", source = "", downloadUrl = "", sha256 = "";
        public int apiVersion = 1;
        public List<String> permissions = new ArrayList<String>();
        public List<String> dependencies = new ArrayList<String>();
        public File file;               // 已安装目录（或旧版 Java 插件包文件）
        public boolean enabled = false;
        public boolean loaded = false;
        public String error = "";
        public String warning = "";   // 命名不规范等中文提示，不拦安装

        public String permissionText() {
            if (permissions.isEmpty()) return "未声明权限";
            StringBuilder sb = new StringBuilder();
            for (String p : permissions) {
                if (sb.length() > 0) sb.append("、");
                sb.append(permissionLabel(p));
            }
            return sb.toString();
        }
    }

    public static String permissionLabel(String p) {
        if ("message.receive".equals(p)) return "接收消息";
        if ("message.reply".equals(p)) return "回复消息";
        if ("log".equals(p)) return "写日志";
        if ("config".equals(p)) return "读写自身配置";
        if ("network".equals(p)) return "访问网络";
        if ("file".equals(p)) return "访问文件";
        if ("ai".equals(p)) return "调用 AI";
        return p;
    }

    private final Core core;
    private final File pluginDir;      // Python 插件解压目录 filesDir/pyplugins/<id>
    private final File legacyDir;      // 旧 Java 插件包目录（只列出提示不支持）
    public final List<PluginInfo> installed =
        Collections.synchronizedList(new ArrayList<PluginInfo>());
    public volatile List<PluginInfo> market = new ArrayList<PluginInfo>();
    public volatile String marketError = "";

    // Python 宿主进程状态
    private Process hostProcess;
    private OutputStreamWriter hostIn;
    private final LinkedBlockingQueue<JSONObject> hostResults =
        new LinkedBlockingQueue<JSONObject>();
    private volatile boolean hostDirty = true;
    private volatile String hostError = "";
    private final Set<String> hostLoadedIds =
        Collections.synchronizedSet(new HashSet<String>());
    private int msgSeq = 0;

    PluginManager(Core core) {
        this.core = core;
        pluginDir = new File(core.ctx.getFilesDir(), "pyplugins");
        if (!pluginDir.exists()) pluginDir.mkdirs();
        legacyDir = new File(core.ctx.getFilesDir(), "plugins");
    }

    // ---------------- 命名规范（纯逻辑，可单测） ----------------
    public static boolean isStandardRepoName(String repo) {
        return repo != null && repo.matches("skybot-plugin-[a-z0-9]+(-[a-z0-9]+)*");
    }
    public static boolean isStandardPluginId(String id) {
        return id != null && id.matches("[a-z0-9]+(-[a-z0-9]+)*");
    }
    public static boolean isStandardPackageName(String fileName) {
        return fileName != null && fileName.toLowerCase()
            .matches("skybot-plugin-[a-z0-9]+(-[a-z0-9]+)*-[0-9][0-9a-z.\\-]*\\.zip");
    }
    /** 命名不规范的中文提示（空串=规范）；只提示不拦安装。 */
    public static String namingWarning(PluginInfo p, String repoName, String packageName) {
        StringBuilder sb = new StringBuilder();
        if (repoName != null && repoName.length() > 0 && !isStandardRepoName(repoName))
            sb.append("仓库名「").append(repoName)
              .append("」不符合规范（应为 skybot-plugin-xxxx，全小写连字符，")
              .append("并给仓库加 Topic：skybot-plugin，市场靠这个检测）。");
        if (p != null && !isStandardPluginId(p.id))
            sb.append("plugin.json 的 id「").append(p.id)
              .append("」不符合规范（应为 xxxx，小写字母数字连字符，如 weather）。");
        if (packageName != null && packageName.length() > 0
                && !isStandardPackageName(packageName))
            sb.append("插件包文件名「").append(packageName)
              .append("」不符合规范（应为 skybot-plugin-xxxx-版本号.zip，")
              .append("如 skybot-plugin-weather-1.0.0.zip）。");
        if (sb.length() > 0)
            sb.append("不符合规范不影响安装，自用插件确认后可继续装；")
              .append("想进市场列表请按规范改名。");
        return sb.toString();
    }

    /** GitHub topic 市场条目（公开 API 搜索 topic:skybot-plugin，无需登录）。 */
    public static class GithubPlugin {
        public String owner = "", name = "", description = "", htmlUrl = "";
        public String updatedAt = "";
        public int stars = 0;
    }
    public volatile List<GithubPlugin> githubMarket = new ArrayList<GithubPlugin>();
    public volatile String githubMarketError = "";
    public volatile boolean githubMarketLoading = false;
    public volatile boolean githubMarketLoaded = false;

    /** 解析 GitHub 搜索 API 返回；只收仓库名规范且带 topic 的仓库。 */
    public static List<GithubPlugin> parseGithubSearch(String json) throws Exception {
        List<GithubPlugin> out = new ArrayList<GithubPlugin>();
        JSONArray items = new JSONObject(json).optJSONArray("items");
        if (items == null) return out;
        for (int i = 0; i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "");
            if (!isStandardRepoName(name)) continue;
            JSONArray topics = o.optJSONArray("topics");
            boolean hasTopic = false;
            if (topics != null) for (int j = 0; j < topics.length(); j++)
                if ("skybot-plugin".equals(topics.optString(j))) hasTopic = true;
            if (!hasTopic) continue;
            GithubPlugin g = new GithubPlugin();
            g.name = name;
            JSONObject owner = o.optJSONObject("owner");
            g.owner = owner == null ? "" : owner.optString("login", "");
            g.description = o.optString("description", "");
            if ("null".equals(g.description)) g.description = "";
            g.stars = o.optInt("stargazers_count", 0);
            g.updatedAt = o.optString("updated_at", "");
            g.htmlUrl = o.optString("html_url",
                "https://github.com/" + g.owner + "/" + g.name);
            out.add(g);
        }
        return out;
    }

    /** 拉取 GitHub topic 市场列表（公开 API，无需登录）。 */
    public List<GithubPlugin> fetchGithubMarket() throws Exception {
        githubMarketLoading = true;
        try {
            String api = "https://api.github.com/search/repositories"
                + "?q=topic%3Askybot-plugin&sort=updated&order=desc&per_page=50";
            String json;
            try {
                json = httpGetText(api, 20000);
            } catch (Exception e) {
                String m = String.valueOf(e.getMessage());
                if (m.contains("403") || m.contains("429"))
                    throw new IOException("GitHub 限流了（没登录每小时次数有限），"
                        + "等一会儿再点刷新重试");
                throw new IOException("连不上 GitHub 市场，检查网络后点刷新重试（"
                    + m + "）");
            }
            githubMarket = parseGithubSearch(json);
            githubMarketError = "";
            githubMarketLoaded = true;
            core.log("插件市场已刷新（GitHub topic），共 " + githubMarket.size() + " 个插件");
            return githubMarket;
        } catch (Exception e) {
            githubMarketError = e.getMessage();
            throw e;
        } finally {
            githubMarketLoading = false;
        }
    }

    // ---------------- 清单校验（纯逻辑，可单测） ----------------
    public static PluginInfo parseManifest(JSONObject o) throws Exception {
        PluginInfo p = new PluginInfo();
        p.id = o.optString("id", "").trim();
        p.name = o.optString("name", "").trim();
        p.version = o.optString("version", "").trim();
        p.author = o.optString("author", "").trim();
        p.description = o.optString("description", "").trim();
        p.entry = o.optString("entry", "main.py").trim();
        if (p.entry.length() == 0) p.entry = "main.py";
        p.repo = o.optString("repo", "").trim();
        p.apiVersion = o.optInt("apiVersion", 1);
        JSONArray perms = o.optJSONArray("permissions");
        if (perms != null) {
            for (int i = 0; i < perms.length(); i++) {
                String s = perms.optString(i, "").trim();
                if (s.length() > 0) p.permissions.add(s);
            }
        }
        JSONArray deps = o.optJSONArray("dependencies");
        if (deps != null) for (int i = 0; i < deps.length(); i++) {
            String d = deps.optString(i, "").trim();
            if (d.length() > 0) p.dependencies.add(d);
        }
        if (!p.id.matches("[A-Za-z0-9._-]{1,64}"))
            throw new IOException("插件清单 id 不合法（只能用字母、数字、点、横线、下划线）");
        if (p.name.length() == 0) throw new IOException("插件清单缺少 name（插件名）");
        if (p.version.length() == 0) throw new IOException("插件清单缺少 version（版本）");
        if (p.entry.contains("..") || p.entry.startsWith("/"))
            throw new IOException("插件清单 entry 路径不合法");
        if (p.apiVersion > API_VERSION)
            throw new IOException("插件需要 API v" + p.apiVersion
                + "，当前Sky Bot只支持 API v" + API_VERSION + "，请先升级Sky Bot");
        return p;
    }

    public static List<PluginInfo> parseMarketIndex(String json) throws Exception {
        List<PluginInfo> out = new ArrayList<PluginInfo>();
        JSONArray arr;
        String t = json.trim();
        if (t.startsWith("[")) {
            arr = new JSONArray(t);
        } else {
            JSONObject root = new JSONObject(t);
            arr = root.optJSONArray("plugins");
            if (arr == null) throw new IOException("市场清单格式不对：缺少 plugins 数组");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            try {
                PluginInfo p = parseManifest(o);
                p.downloadUrl = o.optString("download_url",
                    o.optString("downloadUrl", "")).trim();
                p.sha256 = o.optString("sha256", "").trim().toLowerCase();
                if (p.downloadUrl.length() == 0) continue;
                String[] rp = parseGithubRepo(p.repo);
                String pkg = p.downloadUrl.substring(p.downloadUrl.lastIndexOf('/') + 1);
                p.warning = namingWarning(p, rp == null ? "" : rp[1], pkg);
                out.add(p);
            } catch (Exception e) {
                PluginInfo bad = new PluginInfo();
                bad.id = o.optString("id", "unknown");
                bad.name = o.optString("name", bad.id);
                bad.error = e.getMessage();
                out.add(bad);
            }
        }
        return out;
    }

    /** 版本比较：a>b 返回正数，a<b 负数，相等 0。按数字段比较，非数字段按字符串。 */
    public static int compareVersion(String a, String b) {
        String[] pa = a.replaceFirst("^[vV]", "").split("[.\\-+]");
        String[] pb = b.replaceFirst("^[vV]", "").split("[.\\-+]");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            String sa = i < pa.length ? pa[i] : "0";
            String sb = i < pb.length ? pb[i] : "0";
            try {
                int d = Integer.parseInt(sa) - Integer.parseInt(sb);
                if (d != 0) return d;
            } catch (NumberFormatException e) {
                int d = sa.compareTo(sb);
                if (d != 0) return d;
            }
        }
        return 0;
    }

    public static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    // ---------------- 已安装插件 ----------------
    public synchronized void loadAll() {
        installed.clear();
        File[] dirs = pluginDir.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                try {
                    PluginInfo p = readDirManifest(d);
                    p.file = d;
                    p.enabled = core.cfgB("extplugin_" + p.id, true);
                    p.loaded = p.enabled && hostLoadedIds.contains(p.id);
                    installed.add(p);
                } catch (Exception e) {
                    PluginInfo bad = new PluginInfo();
                    bad.id = d.getName();
                    bad.name = d.getName();
                    bad.file = d;
                    bad.error = "插件损坏：" + e.getMessage();
                    installed.add(bad);
                    core.log("Python插件读取失败（" + d.getName() + "）：" + e.getMessage());
                }
            }
        }
        // 旧版 Java 插件包：不再运行，列出来提示删除或换 Python 版
        File[] legacy = legacyDir.listFiles();
        if (legacy != null) {
            for (File f : legacy) {
                String n = f.getName().toLowerCase();
                if (!(n.endsWith(".zip") || n.endsWith(".jar")
                        || n.endsWith(".ybplugin"))) continue;
                PluginInfo old = new PluginInfo();
                old.id = f.getName();
                old.name = f.getName();
                old.file = f;
                old.enabled = false;
                old.error = "这是旧版 Java 插件，已不再支持，请删除后换 Python 版插件";
                installed.add(old);
            }
        }
        hostDirty = true;
    }

    PluginInfo readDirManifest(File dir) throws Exception {
        File manifest = new File(dir, "plugin.json");
        if (!manifest.exists()) throw new IOException("没有 plugin.json（插件清单）");
        String json = readStream(new FileInputStream(manifest), 1024 * 1024);
        PluginInfo p = parseManifest(new JSONObject(json));
        if (!new File(dir, p.entry).exists())
            throw new IOException("包里没有 " + p.entry + "（插件入口文件）");
        return p;
    }

    PluginInfo readPackageManifest(File f) throws Exception {
        ZipFile zip = new ZipFile(f);
        try {
            ZipEntry manifest = zip.getEntry("plugin.json");
            if (manifest == null) throw new IOException("包里没有 plugin.json（插件清单）");
            String json = readStream(zip.getInputStream(manifest), 1024 * 1024);
            PluginInfo p = parseManifest(new JSONObject(json));
            if (zip.getEntry(p.entry) == null) {
                if (zip.getEntry("classes.dex") != null)
                    throw new IOException("这是旧版 Java 插件包，已不再支持，"
                        + "请用 Python 写插件（包内放 plugin.json + main.py）");
                throw new IOException("包里没有 " + p.entry + "（插件入口文件）");
            }
            return p;
        } finally {
            zip.close();
        }
    }

    /** 服务关闭时停掉 Python 宿主进程（保留安装与启用配置，重启时重新加载）。 */
    public synchronized void unloadAll() {
        stopHost();
        synchronized (installed) {
            for (PluginInfo p : installed) p.loaded = false;
        }
    }

    public synchronized void setEnabled(PluginInfo p, boolean enabled) {
        p.enabled = enabled;
        core.setCfgB("extplugin_" + p.id, enabled);
        if (!enabled) p.loaded = false;
        hostDirty = true;
        reloadHostAsync();
    }

    public synchronized void delete(PluginInfo p) {
        if (p.file != null) deleteRecursive(p.file);
        installed.remove(p);
        hostDirty = true;
        reloadHostAsync();
        core.log("Python插件已删除：" + p.name);
    }

    public PluginInfo findInstalled(String id) {
        synchronized (installed) {
            for (PluginInfo p : installed) if (p.id.equals(id)) return p;
        }
        return null;
    }

    public String pythonStatus() {
        if (hostProcess != null && hostLoadedIds.size() > 0)
            return "Python 3.14 解释器运行中，已加载 " + hostLoadedIds.size() + " 个插件";
        if (hostError.length() > 0) return "Python 解释器异常：" + hostError;
        return "Python 3.14 解释器已内置，启用插件后自动启动";
    }

    // ---------------- Python 宿主进程 ----------------
    List<PluginInfo> enabledPlugins() {
        List<PluginInfo> out = new ArrayList<PluginInfo>();
        synchronized (installed) {
            for (PluginInfo p : installed)
                if (p.enabled && p.error.length() == 0
                        && p.permissions.contains("message.receive")) out.add(p);
        }
        return out;
    }

    void reloadHostAsync() {
        if (!core.running) return;
        new Thread(new Runnable() {
            public void run() {
                synchronized (PluginManager.this) {
                    try { ensureHost(); }
                    catch (Exception e) {
                        core.log("Python插件加载失败：" + e.getMessage());
                    }
                }
            }
        }).start();
    }

    /** 确保宿主进程在跑且插件已加载；调用方须持有 this 锁。 */
    void ensureHost() throws Exception {
        if (hostProcess != null && !hostDirty) return;
        stopHost();
        File home = ensureRuntime();
        String nativeDir = core.ctx.getApplicationInfo().nativeLibraryDir;
        File launcher = new File(nativeDir, "libskybotpython.so");
        if (!launcher.exists())
            throw new IOException("找不到 Python 启动器（libskybotpython.so），"
                + "这个包可能不是 arm64 版");
        ProcessBuilder pb = new ProcessBuilder(
            launcher.getAbsolutePath(), "-u",
            new File(home, "skybot_host.py").getAbsolutePath());
        Map<String, String> env = pb.environment();
        env.put("PYTHONHOME", home.getAbsolutePath());
        env.put("PYTHONPATH", packagesDir().getAbsolutePath());
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("HOME", core.ctx.getFilesDir().getAbsolutePath());
        env.put("TMPDIR", core.ctx.getCacheDir().getAbsolutePath());
        env.put("LD_LIBRARY_PATH", nativeDir);
        env.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
        env.put("LANG", "C.UTF-8");
        pb.redirectErrorStream(false);
        hostProcess = pb.start();
        hostIn = new OutputStreamWriter(hostProcess.getOutputStream(), "UTF-8");
        hostResults.clear();
        final Process proc = hostProcess;
        Thread outThread = new Thread(new Runnable() {
            public void run() { readHostOutput(proc); }
        });
        outThread.setDaemon(true);
        outThread.start();
        Thread errThread = new Thread(new Runnable() {
            public void run() {
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(
                        proc.getErrorStream(), "UTF-8"));
                    String line;
                    while ((line = r.readLine()) != null)
                        if (line.trim().length() > 0)
                            core.log("[Python] " + line.trim());
                } catch (Exception ignored) {}
            }
        });
        errThread.setDaemon(true);
        errThread.start();

        JSONArray specs = new JSONArray();
        for (PluginInfo p : enabledPlugins()) {
            JSONObject s = new JSONObject();
            s.put("id", p.id);
            s.put("dir", p.file.getAbsolutePath());
            s.put("entry", p.entry);
            JSONObject cfg = new JSONObject();
            if (p.permissions.contains("config")) {
                SharedPreferences sp = core.ctx.getSharedPreferences(
                    "plugin_" + p.id, Context.MODE_PRIVATE);
                for (Map.Entry<String, ?> e : sp.getAll().entrySet())
                    cfg.put(e.getKey(), String.valueOf(e.getValue()));
            }
            s.put("config", cfg);
            specs.put(s);
        }
        JSONObject load = new JSONObject();
        load.put("type", "load");
        load.put("plugins", specs);
        sendHost(load);
        JSONObject ready = hostResults.poll(LOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (ready == null || !"ready".equals(ready.optString("type"))) {
            stopHost();
            throw new IOException("Python 解释器启动超时或已退出，"
                + "插件暂时不可用（日志里有 [Python] 开头的详情）");
        }
        hostLoadedIds.clear();
        JSONArray loaded = ready.optJSONArray("loaded");
        if (loaded != null)
            for (int i = 0; i < loaded.length(); i++)
                hostLoadedIds.add(loaded.optString(i));
        JSONObject errors = ready.optJSONObject("errors");
        synchronized (installed) {
            for (PluginInfo p : installed) {
                p.loaded = hostLoadedIds.contains(p.id);
                if (errors != null && errors.has(p.id)) {
                    p.error = "加载失败：" + errors.optString(p.id);
                    core.log("Python插件加载失败（" + p.name + "）："
                        + errors.optString(p.id));
                } else if (p.loaded && p.error.startsWith("加载失败")) {
                    p.error = "";
                }
            }
        }
        hostDirty = false;
        hostError = "";
        if (!hostLoadedIds.isEmpty())
            core.log("Python插件已加载：" + hostLoadedIds.size() + " 个（Python 3.14）");
    }

    void readHostOutput(Process proc) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                proc.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0) continue;
                JSONObject msg;
                try { msg = new JSONObject(line); }
                catch (Exception e) {
                    core.log("[Python] " + line);
                    continue;
                }
                String type = msg.optString("type");
                if ("log".equals(type)) {
                    PluginInfo p = findInstalled(msg.optString("plugin"));
                    if (p == null || p.permissions.contains("log"))
                        core.log("[插件 " + (p == null ? msg.optString("plugin")
                            : p.name) + "] " + msg.optString("text"));
                } else if ("config_set".equals(type)) {
                    PluginInfo p = findInstalled(msg.optString("plugin"));
                    if (p != null && p.permissions.contains("config")) {
                        core.ctx.getSharedPreferences("plugin_" + p.id,
                            Context.MODE_PRIVATE).edit()
                            .putString(msg.optString("key"),
                                msg.optString("value")).apply();
                    }
                } else if ("ai_request".equals(type)) {
                    handleAiRequest(msg);
                } else {
                    hostResults.offer(msg);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (hostProcess == proc) {
                hostDirty = true;
                hostLoadedIds.clear();
            }
        }
    }

    void handleAiRequest(final JSONObject msg) {
        new Thread(new Runnable() {
            public void run() {
                JSONObject resp = new JSONObject();
                try {
                    resp.put("type", "ai_result");
                    resp.put("id", msg.optInt("id"));
                    PluginInfo p = findInstalled(msg.optString("plugin"));
                    if (p == null || !p.permissions.contains("ai")) {
                        resp.put("error", "插件没有声明 ai 权限（plugin.json 的 permissions 加 \"ai\"）");
                    } else {
                        String text = core.aiChat("plugin:" + p.id,
                            msg.optString("prompt"));
                        resp.put("text", text == null ? "" : text);
                    }
                } catch (Exception e) {
                    try { resp.put("error", "AI 调用失败：" + e.getMessage()); }
                    catch (Exception ignored) {}
                }
                try { sendHost(resp); } catch (Exception ignored) {}
            }
        }).start();
    }

    synchronized void sendHost(JSONObject msg) throws Exception {
        if (hostIn == null) throw new IOException("Python 宿主未启动");
        hostIn.write(msg.toString());
        hostIn.write("\n");
        hostIn.flush();
    }

    void stopHost() {
        if (hostProcess != null) {
            try {
                if (hostIn != null) {
                    hostIn.write("{\"type\":\"shutdown\"}\n");
                    hostIn.flush();
                }
            } catch (Exception ignored) {}
            try { hostProcess.destroy(); } catch (Exception ignored) {}
            hostProcess = null;
            hostIn = null;
        }
        hostLoadedIds.clear();
        hostDirty = true;
    }

    /** 首次使用时把标准库和宿主脚本解压到 filesDir/python-runtime。 */
    File ensureRuntime() throws Exception {
        File home = new File(core.ctx.getFilesDir(), "python-runtime");
        File marker = new File(home, ".version");
        String cur = "";
        if (marker.exists()) {
            try { cur = readStream(new FileInputStream(marker), 1024).trim(); }
            catch (Exception ignored) {}
        }
        if (RUNTIME_VERSION.equals(cur)
                && new File(home, "skybot_host.py").exists()) return home;
        core.log("首次启动 Python 解释器，正在解压标准库…");
        deleteRecursive(home);
        home.mkdirs();
        InputStream in = core.ctx.getAssets().open("python-stdlib.zip");
        ZipInputStream zis = new ZipInputStream(in);
        ZipEntry e;
        byte[] buf = new byte[16384];
        while ((e = zis.getNextEntry()) != null) {
            File out = new File(home, e.getName());
            String canon = out.getCanonicalPath();
            if (!canon.startsWith(home.getCanonicalPath())) continue;
            if (e.isDirectory()) { out.mkdirs(); continue; }
            out.getParentFile().mkdirs();
            FileOutputStream fos = new FileOutputStream(out);
            int n;
            while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
            fos.close();
        }
        zis.close();
        copyAsset("skybot_host.py", new File(home, "skybot_host.py"));
        FileOutputStream mf = new FileOutputStream(marker);
        mf.write(RUNTIME_VERSION.getBytes("UTF-8"));
        mf.close();
        core.log("Python 标准库解压完成");
        return home;
    }

    void copyAsset(String name, File out) throws Exception {
        InputStream in = core.ctx.getAssets().open(name);
        FileOutputStream fos = new FileOutputStream(out);
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
        in.close(); fos.close();
    }

    /**
     * 把消息交给 Python 插件。任一插件回复即视为已处理。
     * 插件报错在宿主内隔离；超时杀进程，下条消息自动重启。
     */
    public synchronized String dispatch(MessageEvent event) {
        if (enabledPlugins().isEmpty()) return null;
        try {
            ensureHost();
        } catch (Exception e) {
            hostError = e.getMessage();
            core.log("Python插件不可用：" + e.getMessage());
            return null;
        }
        if (hostLoadedIds.isEmpty()) return null;
        try {
            JSONObject ev = new JSONObject();
            ev.put("platform", event.platform);
            ev.put("chatType", event.chatType);
            ev.put("senderId", event.senderId);
            ev.put("groupId", event.groupId);
            ev.put("text", event.text);
            ev.put("timestampMs", event.timestampMs);
            ev.put("botId", event.botId);
            ev.put("botName", event.botName);
            JSONObject msg = new JSONObject();
            msg.put("type", "message");
            msg.put("id", ++msgSeq);
            msg.put("event", ev);
            sendHost(msg);
            long deadline = System.currentTimeMillis() + DISPATCH_TIMEOUT_MS;
            while (true) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) break;
                JSONObject r = hostResults.poll(wait, TimeUnit.MILLISECONDS);
                if (r == null) break;
                if (!"result".equals(r.optString("type"))) continue;
                PluginInfo p = findInstalled(r.optString("plugin"));
                JSONArray replies = r.optJSONArray("replies");
                if (replies == null || replies.length() == 0) return null;
                if (p != null && !p.permissions.contains("message.reply")) {
                    core.log("Python插件「" + p.name
                        + "」想回复但没声明 message.reply 权限，已忽略");
                    return null;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < replies.length(); i++) {
                    String s = replies.optString(i, "").trim();
                    if (s.length() == 0) continue;
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(s);
                }
                return sb.length() == 0 ? null : sb.toString();
            }
            core.log("Python插件执行超时（超过 "
                + (DISPATCH_TIMEOUT_MS / 1000) + " 秒），已重启解释器，本条消息不回复");
            stopHost();
            return null;
        } catch (Exception e) {
            core.log("Python插件分发失败（已隔离）：" + e.getMessage());
            stopHost();
            return null;
        }
    }

    // ---------------- 下载与安装 ----------------
    /** 下载结果：已校验、待用户确认的暂存包。 */
    public static class Staged {
        public PluginInfo info;
        public File tempFile;
        public String source;
        public String warning = "";
    }

    /**
     * 从 GitHub 仓库链接 / Release 下载链接 / 直链下载并暂存。
     * 调用方拿到 Staged 后必须向用户展示来源、作者、版本、权限并确认，
     * 确认后调 installStaged，取消调 discardStaged。
     */
    public Staged stageFromUrl(String url) throws Exception {
        String u = url.trim();
        if (!u.startsWith("https://"))
            throw new IOException("只支持 HTTPS 链接，请检查链接是否以 https:// 开头");
        String downloadUrl = u;
        String sha = "";
        String source = u;
        String repoName = "";
        String packageName = u.substring(u.lastIndexOf('/') + 1);
        String[] repo = parseGithubRepo(u);
        if (repo != null) {
            repoName = repo[1];
            String api = "https://api.github.com/repos/" + repo[0] + "/" + repo[1]
                + "/releases/latest";
            JSONObject rel;
            try {
                rel = new JSONObject(httpGetText(api, 20000));
            } catch (Exception e) {
                throw new IOException("该插件还没发布安装包（仓库还没有 Release），"
                    + "等作者发布 skybot-plugin-xxxx-版本号.zip 后再装");
            }
            JSONArray assets = rel.optJSONArray("assets");
            JSONObject chosen = null;
            if (assets != null) {
                for (int pass = 0; pass < 2 && chosen == null; pass++) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "").toLowerCase();
                        boolean standard = name.startsWith("skybot-plugin-")
                            && name.endsWith(".zip");
                        boolean anyPkg = name.endsWith(".zip")
                            || name.endsWith(".ybplugin");
                        if (pass == 0 ? standard : anyPkg) { chosen = a; break; }
                    }
                }
            }
            if (chosen == null)
                throw new IOException("该插件还没发布安装包（仓库最新 Release 里没有"
                    + " skybot-plugin-xxxx-版本号.zip），等作者发布后再装");
            packageName = chosen.optString("name", "");
            downloadUrl = chosen.optString("browser_download_url", "");
            String digest = chosen.optString("digest", "");
            if (digest.startsWith("sha256:")) sha = digest.substring(7).toLowerCase();
            source = "GitHub " + repo[0] + "/" + repo[1] + " Release "
                + rel.optString("tag_name", "");
        }
        Staged staged = stageDownload(downloadUrl, sha, source);
        staged.warning = namingWarning(staged.info, repoName, packageName);
        return staged;
    }

    public Staged stageFromMarket(PluginInfo marketItem) throws Exception {
        if (!marketItem.downloadUrl.startsWith("https://"))
            throw new IOException("市场条目的下载链接不是 HTTPS，已拒绝");
        String source = "插件市场" + (marketItem.repo.length() > 0
            ? "（仓库 " + marketItem.repo + "）" : "");
        Staged staged = stageDownload(marketItem.downloadUrl, marketItem.sha256, source);
        staged.warning = marketItem.warning.length() > 0 ? marketItem.warning
            : namingWarning(staged.info, "", "");
        return staged;
    }

    /** 本地 zip 导入暂存（插件页右下角加号选文件后调用）。 */
    public Staged stageFromBytes(byte[] data, String source, String packageName)
            throws Exception {
        if (data.length > MAX_PLUGIN_BYTES)
            throw new IOException("插件包太大（超过 20MB），已拒绝");
        File tmp = new File(core.ctx.getCacheDir(),
            "plugin_stage_" + System.currentTimeMillis() + ".zip");
        FileOutputStream fos = new FileOutputStream(tmp);
        fos.write(data); fos.close();
        try {
            PluginInfo info = readPackageManifest(tmp);
            info.source = source;
            info.sha256 = sha256Hex(data);
            Staged s = new Staged();
            s.info = info; s.tempFile = tmp; s.source = source;
            s.warning = namingWarning(info, "", packageName);
            return s;
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
    }

    /** 一键安装包内示例 Python 插件。 */
    public synchronized PluginInfo installExample() throws Exception {
        InputStream in = core.ctx.getAssets().open("skybot-plugin-hello-1.0.0.zip");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        in.close();
        Staged s = stageFromBytes(bos.toByteArray(), "App 内置示例",
            "skybot-plugin-hello-1.0.0.zip");
        return installStaged(s);
    }

    Staged stageDownload(String downloadUrl, String expectedSha, String source) throws Exception {
        byte[] data = httpGetBytes(core.githubMirrorUrl(downloadUrl), 60000);
        if (data.length > MAX_PLUGIN_BYTES)
            throw new IOException("插件包太大（超过 20MB），已拒绝");
        if (expectedSha != null && expectedSha.length() == 64) {
            String actual = sha256Hex(data);
            if (!actual.equalsIgnoreCase(expectedSha))
                throw new IOException("SHA256 校验不通过，包可能被篡改，已拒绝安装");
        }
        Staged s = stageFromBytes(data, source,
            downloadUrl.substring(downloadUrl.lastIndexOf('/') + 1));
        s.info.downloadUrl = downloadUrl;
        return s;
    }

    public synchronized PluginInfo installStaged(Staged s) throws Exception {
        File dest = new File(pluginDir, s.info.id);
        PluginInfo old = findInstalled(s.info.id);
        deleteRecursive(dest);
        dest.mkdirs();
        long total = 0;
        ZipFile zip = new ZipFile(s.tempFile);
        try {
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            byte[] buf = new byte[16384];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                File out = new File(dest, e.getName());
                if (!out.getCanonicalPath().startsWith(dest.getCanonicalPath()))
                    continue;
                if (e.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                InputStream in = zip.getInputStream(e);
                FileOutputStream fos = new FileOutputStream(out);
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_PLUGIN_BYTES * 3) {
                        fos.close();
                        throw new IOException("插件解压后太大，已拒绝");
                    }
                    fos.write(buf, 0, n);
                }
                fos.close();
            }
        } finally {
            zip.close();
        }
        s.tempFile.delete();
        PluginInfo p = readDirManifest(dest);
        p.file = dest;
        p.source = s.source;
        p.enabled = core.cfgB("extplugin_" + p.id, true);
        if (old != null) installed.remove(old);
        installed.add(p);
        hostDirty = true;
        reloadHostAsync();
        core.log("Python插件已安装：" + p.name + " v" + p.version
            + "（来源 " + s.source + "）");
        if (!p.dependencies.isEmpty()) {
            final PluginInfo fp = p;
            new Thread(new Runnable() { public void run() {
                try {
                    core.log("正在为插件「" + fp.name + "」安装依赖："
                        + fp.dependencies);
                    pipInstall(fp.dependencies, pipIndexUrl(), null);
                    core.log("插件「" + fp.name + "」依赖安装完成");
                } catch (Exception e) {
                    core.log("插件「" + fp.name + "」依赖安装失败：" + e.getMessage()
                        + "（可在插件页 pip 库里手动装）");
                }
            }}).start();
        }
        return p;
    }

    public void discardStaged(Staged s) {
        if (s != null && s.tempFile != null) s.tempFile.delete();
    }

    /** 刷新插件市场列表。 */
    public List<PluginInfo> refreshMarket(String indexUrl) throws Exception {
        String u = indexUrl.trim();
        if (!u.startsWith("https://"))
            throw new IOException("市场地址只支持 HTTPS");
        String json = httpGetText(u, 20000);
        market = parseMarketIndex(json);
        marketError = "";
        core.log("插件市场已刷新，共 " + market.size() + " 个插件");
        return market;
    }

    /** 市场里比已安装版本新的条目数（基础更新检查）。 */
    public int updateCount() {
        int n = 0;
        for (PluginInfo m : market) {
            PluginInfo local = findInstalled(m.id);
            if (local != null && compareVersion(m.version, local.version) > 0) n++;
        }
        return n;
    }

    static String[] parseGithubRepo(String url) {
        String u = url.trim();
        String prefix = "https://github.com/";
        if (!u.startsWith(prefix)) return null;
        String rest = u.substring(prefix.length());
        if (rest.contains("/releases/") || rest.contains("/archive/")
                || rest.endsWith(".zip") || rest.endsWith(".jar")
                || rest.endsWith(".ybplugin")) return null;
        String[] parts = rest.split("/");
        if (parts.length < 2) return null;
        String owner = parts[0], repo = parts[1];
        if (repo.endsWith(".git")) repo = repo.substring(0, repo.length() - 4);
        if (owner.length() == 0 || repo.length() == 0) return null;
        return new String[]{owner, repo};
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.setWritable(true);
        f.delete();
    }


    // ---------------- pip（纯 Python 库） ----------------
    public interface PipLog { void line(String s); }
    public File packagesDir() {
        File d = new File(core.ctx.getFilesDir(), "python-packages");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    public String pipIndexUrl() {
        String u = core.cfg("pipIndexUrl", "").trim();
        if (u.length() == 0) u = "https://pypi.tuna.tsinghua.edu.cn/simple";
        return u;
    }
    public static boolean validPipSpec(String spec) {
        return spec != null && spec.matches(
            "[A-Za-z0-9._-]+(\\[[A-Za-z0-9,._-]+\\])?([<>=!~]=?[A-Za-z0-9.*+!-]+)?");
    }
    /** 首次用 pip 时把 ensurepip 内置 pip wheel 解压到 python-packages。 */
    synchronized void ensurePip() throws Exception {
        File pkgs = packagesDir();
        if (new File(pkgs, "pip").isDirectory()) return;
        File home = ensureRuntime();
        File bundled = new File(home, "lib/python3.14/ensurepip/_bundled");
        File[] wheels = bundled.listFiles();
        File wheel = null;
        if (wheels != null) for (File f : wheels)
            if (f.getName().startsWith("pip-") && f.getName().endsWith(".whl")) wheel = f;
        if (wheel == null) throw new IOException("内置 pip 不见了，请覆盖重装 App");
        ZipFile zip = new ZipFile(wheel);
        try {
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            byte[] buf = new byte[16384];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                File out = new File(pkgs, e.getName());
                if (!out.getCanonicalPath().startsWith(pkgs.getCanonicalPath())) continue;
                if (e.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                InputStream in = zip.getInputStream(e);
                FileOutputStream fos = new FileOutputStream(out);
                int n; while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                fos.close();
            }
        } finally { zip.close(); }
        core.log("pip 已就绪（纯 Python 库可装，带编译的库如 numpy 装不了）");
    }
    /** pip 安装纯 Python 库到 python-packages。log 可为 null。 */
    public void pipInstall(List<String> specs, String indexUrl, final PipLog log)
            throws Exception {
        for (String sp : specs)
            if (!validPipSpec(sp))
                throw new IOException("包名格式不对：" + sp + "（只填包名，如 requests 或 requests==2.32.0）");
        ensurePip();
        File home = ensureRuntime();
        String nativeDir = core.ctx.getApplicationInfo().nativeLibraryDir;
        File launcher = new File(nativeDir, "libskybotpython.so");
        if (!launcher.exists()) throw new IOException("找不到 Python 启动器，这个包可能不是 arm64 版");
        List<String> cmd = new ArrayList<String>();
        cmd.add(launcher.getAbsolutePath()); cmd.add("-u"); cmd.add("-m"); cmd.add("pip");
        cmd.add("install"); cmd.add("--target"); cmd.add(packagesDir().getAbsolutePath());
        cmd.add("--only-binary=:all:"); cmd.add("--no-cache-dir");
        cmd.add("--disable-pip-version-check");
        if (indexUrl != null && indexUrl.trim().length() > 0) {
            cmd.add("-i"); cmd.add(indexUrl.trim());
        }
        cmd.addAll(specs);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> env = pb.environment();
        env.put("PYTHONHOME", home.getAbsolutePath());
        env.put("PYTHONPATH", packagesDir().getAbsolutePath());
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("HOME", core.ctx.getFilesDir().getAbsolutePath());
        env.put("TMPDIR", core.ctx.getCacheDir().getAbsolutePath());
        env.put("LD_LIBRARY_PATH", nativeDir);
        env.put("SSL_CERT_DIR", "/system/etc/security/cacerts");
        env.put("LANG", "C.UTF-8");
        pb.redirectErrorStream(true);
        final Process proc = pb.start();
        final StringBuilder all = new StringBuilder();
        Thread reader = new Thread(new Runnable() { public void run() {
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(
                    proc.getInputStream(), "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    synchronized (all) { all.append(line).append("\n"); }
                    if (log != null) log.line(line);
                    core.log("[pip] " + line);
                }
            } catch (Exception ignored) {}
        }});
        reader.setDaemon(true); reader.start();
        long deadline = System.currentTimeMillis() + 240000;
        int code = -1;
        while (System.currentTimeMillis() < deadline) {
            try { code = proc.exitValue(); break; }
            catch (IllegalThreadStateException e) { Thread.sleep(300); }
        }
        if (code == -1) {
            proc.destroy();
            throw new IOException("pip 安装超时（4 分钟），检查网络或换镜像源重试");
        }
        reader.join(3000);
        if (code != 0) {
            String out;
            synchronized (all) { out = all.toString(); }
            if (out.contains("No matching distribution") || out.contains("Could not find a version"))
                throw new IOException("没有兼容的纯 Python 包（带编译的库如 numpy、Pillow 在安卓上装不了），或包名写错了");
            if (out.contains("Connection") || out.contains("timed out") || out.contains("NameResolution") || out.contains("SSLError"))
                throw new IOException("网络连不上镜像源，检查网络或换镜像源重试");
            throw new IOException("pip 安装失败，看上面日志最后一行");
        }
        hostDirty = true;
        reloadHostAsync();
    }
    /** 已装库列表：每项 [包名, 版本]，扫 dist-info。 */
    public List<String[]> pipList() {
        List<String[]> out = new ArrayList<String[]>();
        File[] dirs = packagesDir().listFiles();
        if (dirs != null) for (File d : dirs) {
            String n = d.getName();
            if (!d.isDirectory() || !n.endsWith(".dist-info")) continue;
            String baseName = n.substring(0, n.length() - ".dist-info".length());
            int dash = baseName.lastIndexOf('-');
            if (dash > 0) out.add(new String[]{baseName.substring(0, dash),
                baseName.substring(dash + 1)});
            else out.add(new String[]{baseName, ""});
        }
        Collections.sort(out, new java.util.Comparator<String[]>() {
            public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); }
        });
        return out;
    }
    /** 卸载：按 dist-info/RECORD 删文件。pip 本体不许卸。 */
    public void pipUninstall(String name) throws Exception {
        if ("pip".equalsIgnoreCase(name)) throw new IOException("pip 本体不能卸载");
        File pkgs = packagesDir();
        File[] dirs = pkgs.listFiles();
        File distInfo = null;
        if (dirs != null) for (File d : dirs) {
            String n = d.getName();
            if (d.isDirectory() && n.endsWith(".dist-info")
                    && n.toLowerCase().startsWith(name.toLowerCase().replace('-', '_') + "-"))
                distInfo = d;
        }
        if (distInfo == null) throw new IOException("没找到已装的库：" + name);
        File record = new File(distInfo, "RECORD");
        if (record.exists()) {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(record), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String path = line.split(",")[0].trim();
                if (path.length() == 0 || path.contains("..")) continue;
                File f = new File(pkgs, path);
                if (f.getCanonicalPath().startsWith(pkgs.getCanonicalPath())) f.delete();
            }
            r.close();
        }
        deleteRecursive(distInfo);
        hostDirty = true;
        reloadHostAsync();
        core.log("pip 已卸载：" + name);
    }

    // ---------------- HTTP（只走 HTTPS，手动跟随重定向） ----------------
    byte[] httpGetBytes(String url, int timeoutMs) throws Exception {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            if (!current.startsWith("https://"))
                throw new IOException("下载链接不是 HTTPS，已拒绝");
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "SkyBot/0.2.1-test");
            c.setRequestProperty("Accept", "application/vnd.github+json, application/json, */*");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("下载重定向缺少地址");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code >= 400) {
                c.disconnect();
                throw new IOException("下载失败 HTTP " + code + "，请检查链接");
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_PLUGIN_BYTES + 1024 * 1024) {
                    c.disconnect();
                    throw new IOException("下载文件太大，已停止");
                }
            }
            c.disconnect();
            return bos.toByteArray();
        }
        throw new IOException("下载重定向次数太多");
    }

    String httpGetText(String url, int timeoutMs) throws Exception {
        return new String(httpGetBytes(url, timeoutMs), "UTF-8");
    }

    static String readStream(InputStream in, int max) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
            if (bos.size() > max) throw new IOException("文件太大");
        }
        return bos.toString("UTF-8");
    }
}
