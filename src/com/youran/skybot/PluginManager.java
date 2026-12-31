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
 * Python 外部插件管理：安装（本地 zip 导入 / 双插件市场（SkyBOT GitHub
 * topic + AstrBot 官方市场索引）/ 仓库链接 /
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
    static final String RUNTIME_VERSION = "3.14.2-11"; // -11: Event 补 get_extra/set_extra 兼容，触发重解压
    static final long DISPATCH_TIMEOUT_MS = 10000;
    static final long LOAD_TIMEOUT_MS = 30000;

    public static class PluginInfo {
        public String id = "", name = "", version = "", author = "", description = "";
        public String entry = "main.py", repo = "", source = "", downloadUrl = "", sha256 = "";
        public String imageUrl = "";   // plugin.json/metadata 的 icon/logo/cover（可为相对路径）
        public List<String> imageUrls = new ArrayList<String>(); // 图标候选地址（按优先级）
        public int apiVersion = 1;
        public List<String> permissions = new ArrayList<String>();
        public List<String> dependencies = new ArrayList<String>();
        public File file;               // 已安装目录（或旧版 Java 插件包文件）
        public boolean enabled = false;
        public boolean loaded = false;
        public String error = "";
        public String warning = "";   // 命名不规范等中文提示，不拦安装
        public String format = "skybot"; // skybot=plugin.json / astrbot=metadata.yaml 兼容
        public List<String> pages = new ArrayList<String>(); // pages/<页>/index.html 的页名，有才显示面板入口
        public boolean hasConfigSchema = false; // 有 _conf_schema.json 才显示配置表单入口
        public String rootPrefix = "";  // zip 内插件根目录前缀（GitHub 源码包的 仓库-分支/）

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
    volatile JSONArray hostLlmTools = new JSONArray();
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
        // 打开 App 就扫描已装插件：覆盖安装/大退后没启动服务，
        // 已安装列表和市场「已安装」判定也不能是空的（看着像插件消失）。
        try { loadAll(); } catch (Exception ignored) {}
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
        public String displayName = "", version = "", downloadUrl = "";
        public String format = "skybot"; // skybot / astrbot（市场来源）
        public String updatedAt = "";
        public int stars = 0;
        public String imageUrl = "";   // 索引/metadata 里的 logo/icon/cover
        public List<String> imageUrls = new ArrayList<String>(); // 图标候选（显式图>仓库logo>作者头像）
    }

    // ---------------- 插件图标字段（市场卡片图片） ----------------
    static final String[] IMAGE_KEYS = {
        "logo", "icon", "cover", "image", "thumbnail", "banner",
        "logo_url", "icon_url", "cover_url", "image_url", "thumbnail_url",
        "logoUrl", "iconUrl", "coverUrl", "imageUrl", "avatar", "avatar_url"
    };
    static String firstImageField(JSONObject o) {
        if (o == null) return "";
        for (String k : IMAGE_KEYS) {
            String v = o.optString(k, "").trim();
            if (v.length() > 0 && !"null".equals(v)) return v;
        }
        // 嵌套一层：metadata / plugin / meta 里也可能带图
        String[] nest = {"metadata", "plugin", "meta"};
        for (String n : nest) {
            JSONObject inner = o.optJSONObject(n);
            if (inner != null) {
                String v = firstImageField(inner);
                if (v.length() > 0) return v;
            }
        }
        return "";
    }
    static void addImageCandidate(List<String> out, String url) {
        if (url == null) return;
        String u = url.trim();
        if (u.length() == 0 || "null".equals(u)) return;
        if (u.startsWith("//")) u = "https:" + u;
        if (!out.contains(u)) out.add(u);
    }
    /** 相对图片路径按 GitHub 仓库 raw 地址补全；绝对地址原样保留。 */
    static String resolveImageUrl(String raw, String owner, String repo) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.length() == 0) return "";
        if (u.startsWith("http://") || u.startsWith("https://")
                || u.startsWith("data:")) return u;
        if (u.startsWith("//")) return "https:" + u;
        String path = u;
        while (path.startsWith("./")) path = path.substring(2);
        if (path.startsWith("/")) path = path.substring(1);
        if (owner != null && owner.length() > 0
                && repo != null && repo.length() > 0)
            return "https://raw.githubusercontent.com/" + owner + "/" + repo
                    + "/HEAD/" + path;
        return u;
    }
    /**
     * 组装图标候选：显式字段（logo/icon/cover）优先，其次仓库根目录
     * logo.png / icon.png（AstrBot/SkyBOT 插件惯例），最后作者 GitHub 头像兜底。
     */
    static List<String> imageCandidates(String explicit, String owner,
                                        String repo, String ownerAvatar) {
        List<String> out = new ArrayList<String>();
        addImageCandidate(out, resolveImageUrl(explicit, owner, repo));
        if (owner != null && owner.length() > 0
                && repo != null && repo.length() > 0) {
            String base = "https://raw.githubusercontent.com/"
                    + owner + "/" + repo + "/HEAD/";
            addImageCandidate(out, base + "logo.png");
            addImageCandidate(out, base + "icon.png");
        }
        addImageCandidate(out, ownerAvatar);
        if ((ownerAvatar == null || ownerAvatar.length() == 0)
                && owner != null && owner.matches("[A-Za-z0-9][A-Za-z0-9-]*"))
            addImageCandidate(out, "https://github.com/" + owner + ".png?size=128");
        return out;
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
            g.displayName = name;
            JSONObject owner = o.optJSONObject("owner");
            g.owner = owner == null ? "" : owner.optString("login", "");
            String ownerAvatar = owner == null ? ""
                    : owner.optString("avatar_url", "");
            g.imageUrl = firstImageField(o);
            g.imageUrls = imageCandidates(g.imageUrl, g.owner, g.name,
                    ownerAvatar);
            if (!g.imageUrls.isEmpty()) g.imageUrl = g.imageUrls.get(0);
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

    // ---------------- AstrBot 官方插件市场（与 Windows/Linux 口径一致） ----------------
    /** AstrBot 官方市场索引：默认官方源，失败回退官方插件集合仓库与 jsDelivr 镜像。
     *  设置里 astrbotMarketUrl 可改成自己的索引地址。 */
    public static final String[] ASTRBOT_MARKET_URLS = {
        "https://cloud.astrbot.app/api/v1/market/plugins.json",
        "https://github.com/AstrBotDevs/AstrBot_Plugins_Collection"
            + "/raw/refs/heads/main/plugin_cache_original.json",
        "https://cdn.jsdelivr.net/gh/AstrBotDevs/AstrBot_Plugins_Collection"
            + "@main/plugin_cache_original.json",
    };
    public volatile List<GithubPlugin> astrbotMarket = new ArrayList<GithubPlugin>();
    public volatile String astrbotMarketError = "";
    public volatile boolean astrbotMarketLoading = false;
    public volatile boolean astrbotMarketLoaded = false;

    /** 解析 AstrBot 市场索引，兼容官方 {$meta,"作者/插件名":{...}} 字典、
     *  旧版列表、{plugins:[...]}/{data:[...]} 包裹；按星标降序。 */
    public static List<GithubPlugin> parseAstrbotMarket(String json) throws Exception {
        List<GithubPlugin> out = new ArrayList<GithubPlugin>();
        String t = json.trim();
        List<String[]> keys = new ArrayList<String[]>();
        List<JSONObject> records = new ArrayList<JSONObject>();
        if (t.startsWith("[")) {
            JSONArray arr = new JSONArray(t);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) { keys.add(new String[]{o.optString("name", "")});
                                 records.add(o); }
            }
        } else {
            JSONObject root = new JSONObject(t);
            JSONArray inner = root.optJSONArray("plugins");
            if (inner == null) inner = root.optJSONArray("data");
            if (inner == null) inner = root.optJSONArray("items");
            if (inner != null) {
                for (int i = 0; i < inner.length(); i++) {
                    JSONObject o = inner.optJSONObject(i);
                    if (o != null) { keys.add(new String[]{o.optString("name", "")});
                                     records.add(o); }
                }
            } else {
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if ("$meta".equals(k)) continue;
                    JSONObject o = root.optJSONObject(k);
                    if (o != null) { keys.add(new String[]{k}); records.add(o); }
                }
            }
        }
        for (int i = 0; i < records.size(); i++) {
            JSONObject r = records.get(i);
            String key = keys.get(i)[0];
            String repo = r.optString("repo", r.optString("url",
                    r.optString("repository", ""))).trim();
            String download = r.optString("download_url",
                    r.optString("downloadUrl", "")).trim();
            String name = r.optString("name", "").trim();
            if (name.length() == 0 && key.contains("/"))
                name = key.substring(key.lastIndexOf('/') + 1);
            if (name.length() == 0 || (repo.length() == 0 && download.length() == 0))
                continue;
            GithubPlugin g = new GithubPlugin();
            g.format = "astrbot";
            g.name = name;
            g.displayName = r.optString("display_name",
                    r.optString("displayName", name));
            if (g.displayName.length() == 0) g.displayName = name;
            g.owner = r.optString("author", "").trim();
            if (g.owner.length() == 0 && key.contains("/"))
                g.owner = key.substring(0, key.indexOf('/'));
            g.description = r.optString("desc", r.optString("description",
                    r.optString("short_desc", "")));
            g.version = r.optString("version", "");
            g.htmlUrl = repo;
            g.downloadUrl = download;
            g.stars = r.optInt("stars", r.optInt("stargazers_count", 0));
            g.updatedAt = r.optString("updated_at", r.optString("updatedAt", ""));
            // 图标：索引 logo/icon/cover 优先；相对路径按仓库补全；
            // 再推导仓库 logo.png/icon.png，最后作者头像兜底
            String[] rp = parseGithubRepo(repo);
            String repoOwner = rp != null ? rp[0] : g.owner;
            String repoName = rp != null ? rp[1] : name;
            g.imageUrl = firstImageField(r);
            g.imageUrls = imageCandidates(g.imageUrl, repoOwner, repoName,
                    r.optString("author_avatar",
                            r.optString("authorAvatar", "")));
            if (!g.imageUrls.isEmpty()) g.imageUrl = g.imageUrls.get(0);
            out.add(g);
        }
        Collections.sort(out, new java.util.Comparator<GithubPlugin>() {
            public int compare(GithubPlugin a, GithubPlugin b) {
                if (a.stars != b.stars) return b.stars - a.stars;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    /** 拉取 AstrBot 官方市场列表（公开索引，无需登录）。 */
    public List<GithubPlugin> fetchAstrbotMarket() throws Exception {
        astrbotMarketLoading = true;
        try {
            String custom = core.cfg("astrbotMarketUrl", "").trim();
            String[] urls = custom.length() > 0
                    ? new String[]{custom} : ASTRBOT_MARKET_URLS;
            Exception last = null;
            for (String url : urls) {
                try {
                    String json = httpGetText(url, 30000);
                    List<GithubPlugin> items = parseAstrbotMarket(json);
                    if (!items.isEmpty()) {
                        astrbotMarket = items;
                        astrbotMarketError = "";
                        astrbotMarketLoaded = true;
                        core.log("AstrBot 插件市场已刷新，共 " + items.size()
                                + " 个插件（索引 " + url + "）");
                        return items;
                    }
                    last = new IOException("索引里没有插件条目");
                } catch (Exception e) {
                    last = e;
                }
            }
            throw new IOException("AstrBot 市场加载失败（中文提示：检查网络；"
                    + "官方索引打不开时可在市场页换索引 URL）："
                    + (last == null ? "" : last.getMessage()));
        } catch (Exception e) {
            astrbotMarketError = e.getMessage();
            throw e;
        } finally {
            astrbotMarketLoading = false;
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
        p.imageUrl = firstImageField(o);
        String[] rp0 = parseGithubRepo(p.repo);
        p.imageUrls = imageCandidates(p.imageUrl,
                rp0 != null ? rp0[0] : "", rp0 != null ? rp0[1] : "", "");
        if (!p.imageUrls.isEmpty() && p.imageUrl.startsWith("http"))
            p.imageUrl = p.imageUrls.get(0);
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

    /** 复制 src 里 dest 没有的数据文件（跳过代码/清单，保留运行时数据）。 */
    static int mergeMissingData(File src, File dest) {
        int copied = 0;
        File[] kids = src == null ? null : src.listFiles();
        if (kids == null) return 0;
        if (!dest.exists()) dest.mkdirs();
        for (File k : kids) {
            String n = k.getName();
            if ("pages".equals(n) || "__pycache__".equals(n)
                    || "plugin.json".equals(n) || "metadata.yaml".equals(n)
                    || "metadata.yml".equals(n) || "requirements.txt".equals(n)
                    || "_conf_schema.json".equals(n) || n.endsWith(".py")
                    || n.endsWith(".pyc")) continue;
            File out = new File(dest, n);
            if (k.isDirectory()) { copied += mergeMissingData(k, out); continue; }
            if (out.exists()) continue;
            try {
                InputStream in = new FileInputStream(k);
                FileOutputStream fos = new FileOutputStream(out);
                byte[] buf = new byte[16384]; int len;
                while ((len = in.read(buf)) != -1) fos.write(buf, 0, len);
                fos.close(); in.close(); copied++;
            } catch (Exception ignored) {}
        }
        return copied;
    }

    /**
     * 大退/杀进程恢复：安装中途被杀会留下 .skybot-bak-<id>-<时间> 隐藏备份，
     * 原来 loadAll 跳过隐藏目录，插件像被删了一样。启动扫描前先恢复：
     * 正式目录没了或损坏 -> 备份改回正式目录；正式目录完好 -> 把备份里的
     * 运行时数据合并回来再删备份。绝不直接删备份里的数据。
     */
    void recoverInterruptedInstalls() {
        File[] dirs = pluginDir.listFiles();
        if (dirs == null) return;
        java.util.List<File> backups = new java.util.ArrayList<File>();
        for (File d : dirs)
            if (d.isDirectory() && d.getName().startsWith(".skybot-bak-"))
                backups.add(d);
        java.util.Collections.sort(backups, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (File backup : backups) {
            if (!backup.isDirectory()) continue;
            String rest = backup.getName().substring(".skybot-bak-".length());
            int dash = rest.lastIndexOf('-');
            String id = dash > 0 ? rest.substring(0, dash) : rest;
            if (id.length() == 0) continue;
            File dest = new File(pluginDir, id);
            boolean destOk = false;
            if (dest.isDirectory()) {
                try { readDirManifest(dest); destOk = true; }
                catch (Exception ignored) { destOk = false; }
            }
            if (!destOk) {
                if (dest.exists()) deleteRecursive(dest);
                if (backup.renameTo(dest))
                    core.log("已恢复安装中途退出留下的插件「" + id
                            + "」（大退不会删插件数据）");
            } else {
                int merged = mergeMissingData(backup, dest);
                deleteRecursive(backup);
                core.log("已清理插件「" + id + "」的安装备份，合并回运行时数据 "
                        + merged + " 个文件");
            }
        }
    }

    public synchronized void loadAll() {
        recoverInterruptedInstalls();
        java.util.Map<String, PluginInfo> prev =
            new java.util.HashMap<String, PluginInfo>();
        synchronized (installed) {
            for (PluginInfo old : installed) prev.put(old.id, old);
        }
        java.util.Set<String> prevIds = new java.util.HashSet<String>(prev.keySet());
        installed.clear();
        File[] dirs = pluginDir.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                if (!d.isDirectory() || d.getName().startsWith(".")) continue;
                try {
                    PluginInfo p = readDirManifest(d);
                    p.file = d;
                    p.enabled = core.cfgB("extplugin_" + p.id, true);
                    p.loaded = p.enabled && hostLoadedIds.contains(p.id);
                    PluginInfo oldP = prev.get(p.id);
                    if (oldP != null && p.loaded
                            && oldP.error.startsWith("加载失败"))
                        p.error = oldP.error;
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
        java.util.Set<String> nowIds = new java.util.HashSet<String>();
        synchronized (installed) {
            for (PluginInfo p : installed) nowIds.add(p.id);
        }
        if (!nowIds.equals(prevIds)) hostDirty = true;
    }

    /** 解析 AstrBot metadata.yaml（只取顶层简单键值，不引 YAML 库）。 */
    public static java.util.Map<String, String> parseMetadataYaml(String text) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<String, String>();
        for (String rawLine : text.split("\n")) {
            String line = rawLine.replace("\r", "");
            if (line.startsWith(" ") || line.startsWith("\t") || line.startsWith("#"))
                continue;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).trim();
            String val = line.substring(colon + 1).trim();
            if ((val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2)
                    || (val.startsWith("'") && val.endsWith("'") && val.length() >= 2))
                val = val.substring(1, val.length() - 1);
            if (key.length() > 0 && val.length() > 0 && !out.containsKey(key))
                out.put(key, val);
        }
        return out;
    }

    /** AstrBot metadata.yaml -> PluginInfo（兼容格式，权限默认全给，安装前已确认）。 */
    public static PluginInfo parseAstrBotMetadata(String yaml, String fallbackId)
            throws Exception {
        java.util.Map<String, String> m = parseMetadataYaml(yaml);
        PluginInfo p = new PluginInfo();
        p.format = "astrbot";
        String rawName = m.containsKey("name") ? m.get("name") : fallbackId;
        p.id = rawName == null ? "" : rawName.trim().toLowerCase()
            .replaceAll("[^a-z0-9._-]", "-");
        if (p.id.length() == 0) p.id = "astrbot-plugin";
        if (p.id.length() > 64) p.id = p.id.substring(0, 64);
        p.name = m.containsKey("display_name") ? m.get("display_name")
            : (rawName == null ? p.id : rawName);
        p.version = m.containsKey("version") ? m.get("version") : "1.0.0";
        p.author = m.containsKey("author") ? m.get("author") : "";
        p.description = m.containsKey("desc") ? m.get("desc")
            : (m.containsKey("description") ? m.get("description") : "");
        p.repo = m.containsKey("repo") ? m.get("repo") : "";
        for (String k : IMAGE_KEYS)
            if (m.containsKey(k)) { p.imageUrl = m.get(k).trim(); break; }
        String[] rp1 = parseGithubRepo(p.repo);
        p.imageUrls = imageCandidates(p.imageUrl,
                rp1 != null ? rp1[0] : "", rp1 != null ? rp1[1] : "", "");
        p.entry = "main.py";
        for (String perm : KNOWN_PERMISSIONS) p.permissions.add(perm);
        return p;
    }

    /** 扫已安装目录：pages/<页>/index.html 列表 + 有没有 _conf_schema.json。 */
    static void scanPagesAndSchema(PluginInfo p, File dir) {
        p.pages.clear();
        File pagesDir = new File(dir, "pages");
        File[] kids = pagesDir.listFiles();
        if (kids != null) {
            java.util.Arrays.sort(kids);
            for (File k : kids)
                if (k.isDirectory() && new File(k, "index.html").exists())
                    p.pages.add(k.getName());
        }
        p.hasConfigSchema = new File(dir, "_conf_schema.json").exists();
    }

    PluginInfo readDirManifest(File dir) throws Exception {
        File manifest = new File(dir, "plugin.json");
        PluginInfo p;
        if (manifest.exists()) {
            String json = readStream(new FileInputStream(manifest), 1024 * 1024);
            p = parseManifest(new JSONObject(json));
        } else if (new File(dir, "metadata.yaml").exists()) {
            String yaml = readStream(new FileInputStream(
                new File(dir, "metadata.yaml")), 256 * 1024);
            p = parseAstrBotMetadata(yaml, dir.getName());
        } else {
            throw new IOException("没有 plugin.json（SkyBOT 插件）也没有 "
                + "metadata.yaml（AstrBot 插件），不是可识别的插件包");
        }
        if (!new File(dir, p.entry).exists())
            throw new IOException("包里没有 " + p.entry + "（插件入口文件）");
        scanPagesAndSchema(p, dir);
        // 本地图标：清单写了相对路径就用包内文件；没写就找根目录 logo/icon/cover
        String localIcon = "";
        if (p.imageUrl.length() > 0 && !p.imageUrl.startsWith("http")) {
            File f = new File(dir, p.imageUrl);
            try {
                if (f.isFile() && f.getCanonicalPath()
                        .startsWith(dir.getCanonicalPath()))
                    localIcon = f.getAbsolutePath();
            } catch (Exception ignored) {}
        }
        if (localIcon.length() == 0) {
            String[] names = {"logo.png", "icon.png", "cover.png",
                    "logo.jpg", "icon.jpg", "logo.webp", "icon.webp"};
            for (String n : names) {
                File f = new File(dir, n);
                if (f.isFile()) { localIcon = f.getAbsolutePath(); break; }
            }
        }
        if (localIcon.length() > 0) {
            p.imageUrls.add(0, localIcon);
            p.imageUrl = localIcon;
        }
        File req = new File(dir, "requirements.txt");
        if (req.exists() && p.dependencies.isEmpty()) {
            String text = readStream(new FileInputStream(req), 64 * 1024);
            for (String line : text.split("\n")) {
                String d = line.trim();
                if (d.length() == 0 || d.startsWith("#") || d.startsWith("-")) continue;
                int hash = d.indexOf(" #");
                if (hash > 0) d = d.substring(0, hash).trim();
                if (validPipSpec(d)) p.dependencies.add(d);
            }
        }
        return p;
    }

    PluginInfo readPackageManifest(File f) throws Exception {
        ZipFile zip = new ZipFile(f);
        try {
            // 找插件根：plugin.json / metadata.yaml 所在目录最浅的一处。
            // GitHub 源码包是 仓库-分支/metadata.yaml，本地打包常在根目录。
            String prefix = null;
            boolean astrbot = false;
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (name.startsWith("__MACOSX/")) continue;
                boolean isJson = name.equals("plugin.json")
                    || name.endsWith("/plugin.json");
                boolean isYaml = name.equals("metadata.yaml")
                    || name.endsWith("/metadata.yaml");
                if (!isJson && !isYaml) continue;
                String dir = name.substring(0,
                    name.length() - (isJson ? "plugin.json" : "metadata.yaml").length());
                if (prefix == null || dir.length() < prefix.length()) {
                    prefix = dir;
                    astrbot = isYaml;
                }
            }
            if (prefix == null) {
                if (zip.getEntry("classes.dex") != null)
                    throw new IOException("这是旧版 Java 插件包，已不再支持，"
                        + "请用 Python 写插件（SkyBOT：plugin.json + main.py；"
                        + "AstrBot：metadata.yaml + main.py）");
                throw new IOException("包里没有 plugin.json（SkyBOT 插件）也没有 "
                    + "metadata.yaml（AstrBot 插件），不是可识别的插件包");
            }
            PluginInfo p;
            if (astrbot) {
                String yaml = readStream(zip.getInputStream(
                    zip.getEntry(prefix + "metadata.yaml")), 256 * 1024);
                String fallback = prefix.replace("/", "");
                p = parseAstrBotMetadata(yaml,
                    fallback.length() > 0 ? fallback : "astrbot-plugin");
            } else {
                String json = readStream(zip.getInputStream(
                    zip.getEntry(prefix + "plugin.json")), 1024 * 1024);
                p = parseManifest(new JSONObject(json));
            }
            p.rootPrefix = prefix;
            if (zip.getEntry(prefix + p.entry) == null)
                throw new IOException("包里没有 " + p.entry + "（插件入口文件）");
            // pages 面板与配置 schema（zip 内预扫，确认弹窗就能提示）
            java.util.Enumeration<? extends ZipEntry> en2 = zip.entries();
            while (en2.hasMoreElements()) {
                String name = en2.nextElement().getName();
                if (!name.startsWith(prefix)) continue;
                String rel = name.substring(prefix.length());
                if (rel.equals("_conf_schema.json")) p.hasConfigSchema = true;
                if (rel.startsWith("pages/") && rel.endsWith("/index.html")) {
                    String page = rel.substring(6, rel.length() - 11);
                    if (page.length() > 0 && !page.contains("/"))
                        p.pages.add(page);
                }
            }
            Collections.sort(p.pages);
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

    public synchronized void delete(PluginInfo p) { delete(p, false); }

    /** 删除插件；purge=true 时连配置和 plugin-data 数据一起清。 */
    public synchronized void delete(PluginInfo p, boolean purge) {
        if (p.file != null) deleteRecursive(p.file);
        installed.remove(p);
        if (purge) {
            core.ctx.getSharedPreferences("plugin_" + p.id,
                    Context.MODE_PRIVATE).edit().clear().commit();
            core.sp.edit().remove("extplugin_" + p.id).commit();
            File dataBase = new File(core.ctx.getFilesDir(), "plugin-data");
            deleteRecursive(new File(dataBase, p.id));
            String safeName = p.name.replace("/", "_").replace("\\", "_");
            if (!safeName.equals(p.id))
                deleteRecursive(new File(dataBase, safeName));
        }
        hostDirty = true;
        reloadHostAsync();
        core.log("Python插件已删除：" + p.name
                + (purge ? "（配置和数据已清）" : "（配置和数据保留）"));
    }

    /** 重载插件：重新扫描目录并重启 Python 宿主（单个/全部都走宿主重载）。 */
    public void reloadPlugins(final Runnable done) {
        new Thread(new Runnable() {
            public void run() {
                synchronized (PluginManager.this) {
                    loadAll();
                    hostDirty = true;
                    if (core.running) {
                        try { ensureHost(); }
                        catch (Exception e) {
                            core.log("插件重载失败：" + e.getMessage());
                        }
                    } else {
                        stopHost();
                    }
                }
                if (done != null) done.run();
            }
        }).start();
    }

    static String normPluginKey(String s) {
        if (s == null) return "";
        String v = s.trim().toLowerCase();
        for (String pre : new String[]{"astrbot_plugin_", "astrbot-plugin-",
                "skybot-plugin-", "astrbot_", "skybot_"})
            if (v.startsWith(pre)) v = v.substring(pre.length());
        return v.replaceAll("[^a-z0-9]", "");
    }

    /** 市场条目匹配已安装插件（id/仓库名/显示名归一化比对）。 */
    public PluginInfo findInstalledForMarket(GithubPlugin g) {
        if (g == null) return null;
        java.util.Set<String> keys = new java.util.HashSet<String>();
        keys.add(normPluginKey(g.name));
        keys.add(normPluginKey(g.displayName));
        String[] rp = parseGithubRepo(g.htmlUrl);
        if (rp != null) keys.add(normPluginKey(rp[1]));
        keys.remove("");
        synchronized (installed) {
            for (PluginInfo p : installed) {
                if (keys.contains(normPluginKey(p.id))
                        || keys.contains(normPluginKey(p.name))
                        || (p.file != null
                            && keys.contains(normPluginKey(p.file.getName()))))
                    return p;
            }
        }
        return null;
    }

    public static class PluginUpdate {
        public PluginInfo local;
        public GithubPlugin market;
    }

    /** 检查已装插件更新：拉 AstrBot + SkyBOT 市场，按版本比对。 */
    public java.util.List<PluginUpdate> checkPluginUpdates() {
        loadAll();
        java.util.Map<String, PluginUpdate> byId =
            new java.util.LinkedHashMap<String, PluginUpdate>();
        java.util.List<GithubPlugin> all =
            new java.util.ArrayList<GithubPlugin>();
        try { all.addAll(fetchAstrbotMarket()); } catch (Exception ignored) {}
        try { all.addAll(fetchGithubMarket()); } catch (Exception ignored) {}
        for (GithubPlugin g : all) {
            if (g.version == null || g.version.length() == 0) continue;
            PluginInfo local = findInstalledForMarket(g);
            if (local == null) continue;
            if (compareVersion(g.version, local.version) <= 0) continue;
            PluginUpdate old = byId.get(local.id);
            if (old == null
                    || compareVersion(g.version, old.market.version) > 0) {
                PluginUpdate u = new PluginUpdate();
                u.local = local; u.market = g;
                byId.put(local.id, u);
            }
        }
        return new java.util.ArrayList<PluginUpdate>(byId.values());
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

    // ---------------- 插件配置（_conf_schema 表单 / 面板 bridge / 宿主共用） ----------------
    /** 读 _conf_schema.json（没有或坏了返回 null）。 */
    public JSONObject readConfigSchema(PluginInfo p) {
        if (p == null || p.file == null) return null;
        File f = new File(p.file, "_conf_schema.json");
        if (!f.exists()) return null;
        try {
            return new JSONObject(readStream(new FileInputStream(f), 1024 * 1024));
        } catch (Exception e) {
            core.log("插件「" + p.name + "」_conf_schema.json 解析失败：" + e.getMessage());
            return null;
        }
    }

    /** schema 里各字段的默认值（object 递归 items）。 */
    public static JSONObject schemaDefaults(JSONObject schema) {
        JSONObject out = new JSONObject();
        if (schema == null) return out;
        Iterator<String> keys = schema.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject field = schema.optJSONObject(k);
            if (field == null) continue;
            try {
                if ("object".equals(field.optString("type"))) {
                    JSONObject sub = schemaDefaults(field.optJSONObject("items"));
                    JSONObject def = field.optJSONObject("default");
                    if (def != null) {
                        Iterator<String> dk = def.keys();
                        while (dk.hasNext()) { String d = dk.next(); sub.put(d, def.get(d)); }
                    }
                    out.put(k, sub);
                } else if (field.has("default")) {
                    out.put(k, field.get("default"));
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** 插件当前配置：schema 默认值打底，已保存值覆盖，旧版字符串键并入。 */
    public JSONObject getPluginConfig(PluginInfo p) {
        JSONObject out = schemaDefaults(readConfigSchema(p));
        SharedPreferences sp = core.ctx.getSharedPreferences(
            "plugin_" + p.id, Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if ("__config_json".equals(e.getKey())) continue;
            try { out.put(e.getKey(), e.getValue()); } catch (Exception ignored) {}
        }
        String saved = sp.getString("__config_json", "");
        if (saved != null && saved.length() > 0) {
            try {
                JSONObject o = new JSONObject(saved);
                Iterator<String> keys = o.keys();
                while (keys.hasNext()) { String k = keys.next(); out.put(k, o.get(k)); }
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** 保存插件配置（表单/面板/宿主 save_config 都走这里），保存后重载宿主生效。 */
    public synchronized void savePluginConfig(PluginInfo p, JSONObject cfg) {
        core.ctx.getSharedPreferences("plugin_" + p.id, Context.MODE_PRIVATE)
            .edit().putString("__config_json", cfg.toString()).commit();
        hostDirty = true;
        reloadHostAsync();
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
            s.put("format", p.format);
            JSONObject cfg = new JSONObject();
            if (p.permissions.contains("config")) cfg = getPluginConfig(p);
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
        JSONArray tools = ready.optJSONArray("llm_tools");
        hostLlmTools = tools == null ? new JSONArray() : tools;
        if (hostLlmTools.length() > 0)
            core.log("插件 LLM 工具已注册：" + hostLlmTools.length() + " 个");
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
                        // 值可能是字符串/数字/布尔/对象，统一并入 __config_json；
                        // 字符串同时写旧键，兼容老插件 context.config 读法。
                        try {
                            JSONObject cfg = getPluginConfig(p);
                            cfg.put(msg.optString("key"), msg.opt("value"));
                            core.ctx.getSharedPreferences("plugin_" + p.id,
                                Context.MODE_PRIVATE).edit()
                                .putString("__config_json", cfg.toString())
                                .putString(msg.optString("key"),
                                    msg.optString("value")).commit();
                        } catch (Exception ignored) {}
                    }
                } else if ("config_save".equals(type)) {
                    PluginInfo p = findInstalled(msg.optString("plugin"));
                    JSONObject cfg = msg.optJSONObject("config");
                    if (p != null && cfg != null
                            && p.permissions.contains("config")) {
                        // 宿主内 save_config：只落盘不重载，避免把正在跑的插件重启
                        core.ctx.getSharedPreferences("plugin_" + p.id,
                            Context.MODE_PRIVATE).edit()
                            .putString("__config_json", cfg.toString()).commit();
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
    /** 插件 @filter.llm_tool 注册的工具（OpenAI tools 格式）。 */
    public synchronized JSONArray openAiLlmTools() {
        JSONArray out = new JSONArray();
        if (enabledPlugins().isEmpty()) return out;
        try {
            ensureHost();
        } catch (Exception e) {
            return out;
        }
        for (int i = 0; i < hostLlmTools.length(); i++) {
            JSONObject t = hostLlmTools.optJSONObject(i);
            if (t == null) continue;
            try {
                JSONObject fn = new JSONObject();
                fn.put("name", t.optString("name"));
                fn.put("description", t.optString("description"));
                JSONObject params = t.optJSONObject("parameters");
                fn.put("parameters", params == null
                        ? new JSONObject("{\"type\":\"object\",\"properties\":{}}")
                        : params);
                JSONObject tool = new JSONObject();
                tool.put("type", "function");
                tool.put("function", fn);
                out.put(tool);
            } catch (Exception ignored) {}
        }
        return out;
    }

    public synchronized String callLlmTool(String name, JSONObject args) {
        try {
            ensureHost();
            JSONObject msg = new JSONObject();
            msg.put("type", "llm_tool_call");
            msg.put("id", ++msgSeq);
            msg.put("name", name);
            msg.put("args", args == null ? new JSONObject() : args);
            msg.put("event", new JSONObject());
            sendHost(msg);
            long deadline = System.currentTimeMillis() + 30000;
            while (true) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) break;
                JSONObject r = hostResults.poll(wait, TimeUnit.MILLISECONDS);
                if (r == null) break;
                if ("llm_tool_result".equals(r.optString("type")))
                    return r.optString("text", "");
            }
            return "工具调用超时";
        } catch (Exception e) {
            return "工具调用失败：" + e.getMessage();
        }
    }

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
    /**
     * 填链接导入：GitHub 仓库链接 / Release 链接 / zip 直链都可。
     * 双市场（SkyBOT topic / AstrBot 官方市场）安装和填链接导入都走这里。
     * 仓库没有 Release 安装包时
     * 自动改下 GitHub 源码包（archive zip，AstrBot 插件多是这种）。
     */
    /** 安装实时进度：阶段 + 百分比 + 日志行（下载/解压/pip 全程）。 */
    public interface Progress {
        void update(String stage, int percent, String log);
    }

    static void prog(Progress p, String stage, int percent, String log) {
        if (p != null) p.update(stage, percent, log);
    }

    public Staged stageFromUrl(String url) throws Exception {
        return stageFromUrl(url, null);
    }

    public Staged stageFromUrl(String url, Progress progress) throws Exception {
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
            JSONObject chosen = null;
            String tag = "";
            try {
                String api = "https://api.github.com/repos/" + repo[0] + "/" + repo[1]
                    + "/releases/latest";
                JSONObject rel = new JSONObject(httpGetText(api, 20000));
                tag = rel.optString("tag_name", "");
                JSONArray assets = rel.optJSONArray("assets");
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
            } catch (Exception ignored) {
                // 没有 Release 或被限流：下面回退源码包
            }
            if (chosen != null) {
                packageName = chosen.optString("name", "");
                downloadUrl = chosen.optString("browser_download_url", "");
                String digest = chosen.optString("digest", "");
                if (digest.startsWith("sha256:"))
                    sha = digest.substring(7).toLowerCase();
                source = "GitHub " + repo[0] + "/" + repo[1] + " Release " + tag;
            } else {
                // 回退源码包：先 main 后 master（链接带 /tree/分支 时用该分支）
                String branch = "";
                int treeAt = u.indexOf("/tree/");
                if (treeAt > 0) branch = u.substring(treeAt + 6).split("/")[0];
                String[] branches = branch.length() > 0
                    ? new String[]{branch} : new String[]{"main", "master"};
                Exception last = null;
                for (String b : branches) {
                    String archive = "https://github.com/" + repo[0] + "/" + repo[1]
                        + "/archive/refs/heads/" + b + ".zip";
                    try {
                        prog(progress, "查找安装包", 3,
                                "没有 Release 安装包，下载仓库源码包（" + b + "）…");
                        Staged staged = stageDownload(archive, "",
                            "GitHub " + repo[0] + "/" + repo[1] + " 源码包（" + b + "）",
                            progress);
                        staged.warning = stageWarning(staged.info, repoName, "");
                        return staged;
                    } catch (Exception e) {
                        last = e;
                    }
                }
                throw new IOException("这个仓库下不到插件包：没有 Release 安装包，"
                    + "源码包也下载失败（" + (last == null ? "" : last.getMessage())
                    + "）。检查链接是不是插件仓库，或改填 zip 直链");
            }
        }
        Staged staged = stageDownload(downloadUrl, sha, source, progress);
        staged.warning = stageWarning(staged.info, repoName, packageName);
        return staged;
    }

    /** 安装确认提示：AstrBot 插件不套 SkyBOT 命名规范，改提示兼容范围。 */
    static String stageWarning(PluginInfo info, String repoName, String packageName) {
        if (info != null && "astrbot".equals(info.format))
            return "这是 AstrBot 插件，走 SkyBOT 兼容层运行：基础指令/关键词/正则、"
                + "_conf_schema 配置、pages 面板可用；用到 AstrBot 深度 API 的功能"
                + "可能不完全支持。";
        return namingWarning(info, repoName, packageName);
    }

    public Staged stageFromMarket(PluginInfo marketItem) throws Exception {
        return stageFromMarket(marketItem, null);
    }

    public Staged stageFromMarket(PluginInfo marketItem, Progress progress)
            throws Exception {
        if (!marketItem.downloadUrl.startsWith("https://"))
            throw new IOException("市场条目的下载链接不是 HTTPS，已拒绝");
        String source = "插件市场" + (marketItem.repo.length() > 0
            ? "（仓库 " + marketItem.repo + "）" : "");
        Staged staged = stageDownload(marketItem.downloadUrl, marketItem.sha256,
                source, progress);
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
            s.warning = stageWarning(info, "", packageName);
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

    Staged stageDownload(String downloadUrl, String expectedSha, String source)
            throws Exception {
        return stageDownload(downloadUrl, expectedSha, source, null);
    }

    Staged stageDownload(String downloadUrl, String expectedSha, String source,
                         Progress progress) throws Exception {
        prog(progress, "下载插件包", 5, "开始下载插件包…");
        byte[] data = httpGetBytes(core.githubMirrorUrl(downloadUrl), 60000, progress);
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
        return installStaged(s, null);
    }

    public synchronized PluginInfo installStaged(Staged s, final Progress progress)
            throws Exception {
        // 取消回滚：旧插件先改名备份，记下依赖目录安装前名单；
        // 取消/失败时删本次已装数据（插件目录+新装依赖），旧版恢复。
        File dest = new File(pluginDir, s.info.id);
        File backup = new File(pluginDir,
                ".skybot-bak-" + s.info.id + "-" + System.currentTimeMillis());
        boolean hadOld = dest.isDirectory();
        PluginInfo oldInfo = findInstalled(s.info.id);
        java.util.Set<String> pkgsBefore = new java.util.HashSet<String>();
        File[] before = packagesDir().listFiles();
        if (before != null) for (File f : before) pkgsBefore.add(f.getName());
        if (hadOld) dest.renameTo(backup);
        try {
            PluginInfo p = installStagedInner(s, progress);
            if (hadOld) { mergeMissingData(backup, dest); deleteRecursive(backup); }
            return p;
        } catch (Exception e) {
            deleteRecursive(dest);
            if (hadOld && backup.isDirectory()) backup.renameTo(dest);
            int removed = 0;
            File[] after = packagesDir().listFiles();
            if (after != null) for (File f : after) {
                if (!pkgsBefore.contains(f.getName())) {
                    deleteRecursive(f);
                    removed++;
                }
            }
            PluginInfo cur = findInstalled(s.info.id);
            if (cur != null) installed.remove(cur);
            if (oldInfo != null && hadOld) installed.add(oldInfo);
            discardStaged(s);
            hostDirty = true;
            reloadHostAsync();
            core.log("插件安装已取消/失败：已删除本次已装数据"
                    + (hadOld ? "，旧版已恢复" : "")
                    + "，新装依赖删除 " + removed + " 项");
            throw e;
        }
    }

    synchronized PluginInfo installStagedInner(Staged s,
            final Progress progress) throws Exception {
        prog(progress, "解压插件包", 58, "开始解压插件包…");
        File dest = new File(pluginDir, s.info.id);
        PluginInfo old = findInstalled(s.info.id);
        deleteRecursive(dest);
        dest.mkdirs();
        long total = 0;
        ZipFile zip = new ZipFile(s.tempFile);
        try {
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            int totalEntries = Math.max(1, zip.size());
            int doneEntries = 0;
            byte[] buf = new byte[16384];
            String prefix = s.info.rootPrefix == null ? "" : s.info.rootPrefix;
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String rel = e.getName();
                if (rel.startsWith("__MACOSX/")) continue;
                if (prefix.length() > 0) {
                    if (!rel.startsWith(prefix)) continue;
                    rel = rel.substring(prefix.length());
                    if (rel.length() == 0) continue;
                }
                File out = new File(dest, rel);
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
                doneEntries++;
                prog(progress, "解压插件包",
                        58 + 17 * doneEntries / totalEntries,
                        "解压 " + doneEntries + "/" + totalEntries + " " + rel);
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
        // 依赖逐个自动下载：无轮子/重编译库跳过降级，没声明的常用库扫 import 补
        java.util.List<String> allDeps = new ArrayList<String>(p.dependencies);
        for (String extra : scanMissingImports(dest, allDeps)) {
            allDeps.add(extra);
            prog(progress, "依赖检查", 79,
                    "扫到插件用到但没声明的库，自动补装：" + extra);
            core.log("插件「" + p.name + "」扫到用到但没声明的库，自动补装：" + extra);
        }
        if (!allDeps.isEmpty() && progress != null) {
            installDepsDegrade(p, allDeps, progress);
        } else if (!allDeps.isEmpty()) {
            final PluginInfo fp = p;
            final java.util.List<String> fdeps = allDeps;
            new Thread(new Runnable() { public void run() {
                installDepsDegrade(fp, fdeps, null);
            }}).start();
        } else {
            prog(progress, "依赖检查", 92, "没有需要 pip 安装的依赖");
            core.log("插件「" + p.name + "」没有需要 pip 安装的依赖");
        }
        prog(progress, "加载插件", 100, "安装完成");
        return p;
    }


    // 安卓无轮子但有内置纯 Python 替身的库：不走 pip，直接用替身
    static final java.util.Set<String> STUB_DEPS = new java.util.HashSet<String>(
            java.util.Arrays.asList("pydantic", "pydantic-core", "pyyaml",
                    "mcp", "faiss-cpu", "faiss", "faiss-gpu", "quart",
                    "werkzeug", "pillow"));
    static final java.util.Set<String> HEAVY_DEPS = new java.util.HashSet<String>(
            java.util.Arrays.asList("faiss-cpu", "faiss", "faiss-gpu", "torch",
                    "tensorflow", "jax", "cupy", "paddle", "onnxruntime-gpu",
                    "numpy", "pandas", "pillow", "lxml", "opencv-python",
                    "opencv-python-headless"));
    static final java.util.Map<String, String> IMPORT_PKG =
            new java.util.HashMap<String, String>();
    static {
        IMPORT_PKG.put("mcp", "mcp");
        IMPORT_PKG.put("yaml", "pyyaml");
        IMPORT_PKG.put("bs4", "beautifulsoup4");
        IMPORT_PKG.put("Crypto", "pycryptodome");
        IMPORT_PKG.put("httpx", "httpx");
        IMPORT_PKG.put("aiohttp", "aiohttp");
        IMPORT_PKG.put("requests", "requests");
        IMPORT_PKG.put("openai", "openai");
        IMPORT_PKG.put("pydantic", "pydantic");
        IMPORT_PKG.put("fastapi", "fastapi");
        IMPORT_PKG.put("websockets", "websockets");
        IMPORT_PKG.put("dotenv", "python-dotenv");
        IMPORT_PKG.put("schedule", "schedule");
        IMPORT_PKG.put("dateutil", "python-dateutil");
        IMPORT_PKG.put("qrcode", "qrcode");
        IMPORT_PKG.put("jieba", "jieba");
        IMPORT_PKG.put("quart", "quart");
        IMPORT_PKG.put("werkzeug", "werkzeug");
        IMPORT_PKG.put("flask", "flask");
        IMPORT_PKG.put("sqlalchemy", "sqlalchemy");
        IMPORT_PKG.put("redis", "redis");
        IMPORT_PKG.put("jwt", "pyjwt");
        IMPORT_PKG.put("cryptography", "cryptography");
        IMPORT_PKG.put("loguru", "loguru");
        IMPORT_PKG.put("tenacity", "tenacity");
        IMPORT_PKG.put("aiofiles", "aiofiles");
        IMPORT_PKG.put("apscheduler", "apscheduler");
        IMPORT_PKG.put("emoji", "emoji");
        IMPORT_PKG.put("pypinyin", "pypinyin");
        IMPORT_PKG.put("markdown", "markdown");
        IMPORT_PKG.put("feedparser", "feedparser");
        IMPORT_PKG.put("psutil", "psutil");
        IMPORT_PKG.put("minio", "minio");
        IMPORT_PKG.put("boto3", "boto3");
        IMPORT_PKG.put("oss2", "oss2");
        IMPORT_PKG.put("qiniu", "qiniu");
        IMPORT_PKG.put("PIL", "pillow");
        IMPORT_PKG.put("numpy", "numpy");
        IMPORT_PKG.put("pandas", "pandas");
        IMPORT_PKG.put("lxml", "lxml");
    }

    /** 扫插件源码 import，常用库没声明也自动补装。 */
    java.util.List<String> scanMissingImports(File dir,
            java.util.List<String> declared) {
        java.util.Set<String> found = new java.util.TreeSet<String>();
        scanPyImports(dir, found);
        java.util.Set<String> declaredNames = new java.util.HashSet<String>();
        for (String d : declared)
            declaredNames.add(d.split("[<>=!~\\[ ]")[0].trim().toLowerCase());
        java.util.List<String> out = new ArrayList<String>();
        for (String pkg : found)
            if (!declaredNames.contains(pkg.toLowerCase())) out.add(pkg);
        return out;
    }

    void scanPyImports(File dir, java.util.Set<String> found) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (!"pages".equals(f.getName())) scanPyImports(f, found);
                continue;
            }
            if (!f.getName().endsWith(".py")) continue;
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                java.io.FileInputStream fis = new java.io.FileInputStream(f);
                byte[] buf = new byte[8192]; int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
                fis.close();
                String text = new String(bos.toByteArray(), "UTF-8");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                        "(?m)^\\s*(?:from|import)\\s+([A-Za-z_][A-Za-z0-9_]*)")
                        .matcher(text);
                while (m.find()) {
                    String pkg = IMPORT_PKG.get(m.group(1));
                    if (pkg != null) found.add(pkg);
                }
            } catch (Exception ignored) {}
        }
    }

    /** 逐个装依赖：重编译/无轮子跳过降级，失败不拦插件启用。 */
    void installDepsDegrade(PluginInfo p, java.util.List<String> deps,
            final Progress progress) {
        int installed = 0, skipped = 0;
        core.log("插件「" + p.name + "」开始安装依赖（共 " + deps.size()
                + " 个）：" + deps);
        for (int i = 0; i < deps.size(); i++) {
            String dep = deps.get(i);
            int pct = 78 + 16 * i / Math.max(deps.size(), 1);
            String name = dep.split("[<>=!~\\[ ]")[0].trim().toLowerCase();
            if (STUB_DEPS.contains(name)) {
                installed++;
                String msg = dep + " 安卓上没有可用轮子，已用内置纯 Python "
                        + "替身（yaml/pydantic/mcp/faiss/quart/PIL 常用 API），不用 pip 下载";
                prog(progress, "pip 安装依赖", pct, msg);
                core.log("插件「" + p.name + "」" + msg);
                continue;
            }
            if (HEAVY_DEPS.contains(name)) {
                skipped++;
                String msg = "跳过 " + dep + "：安卓上没有可用轮子/需本地编译，"
                        + "已降级（faiss 等有内置纯 Python 替身）";
                prog(progress, "pip 安装依赖", pct, msg);
                core.log("插件「" + p.name + "」" + msg);
                continue;
            }
            prog(progress, "pip 安装依赖", pct,
                    "下载依赖 " + (i + 1) + "/" + deps.size() + "：" + dep);
            core.log("插件「" + p.name + "」下载依赖 " + (i + 1) + "/"
                    + deps.size() + "：" + dep);
            try {
                final int fpct = pct;
                pipInstall(java.util.Collections.singletonList(dep),
                        pipIndexUrl(), new PipLog() {
                    public void line(String s) {
                        prog(progress, "pip 安装依赖", fpct, s);
                    }
                });
                installed++;
                core.log("插件「" + p.name + "」依赖已安装：" + dep);
            } catch (Exception e) {
                skipped++;
                String msg = "依赖 " + dep + " 没装上，已跳过降级（插件照常启用）："
                        + e.getMessage();
                prog(progress, "pip 安装依赖", pct, msg);
                core.log("插件「" + p.name + "」" + msg);
            }
        }
        prog(progress, "pip 安装依赖", 94,
                "依赖处理完：装上 " + installed + " 个，跳过 " + skipped + " 个");
        core.log("插件「" + p.name + "」依赖处理完：装上 " + installed
                + " 个，跳过 " + skipped + " 个");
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


    /** 面板 bridge apiGet/apiPost：转发到插件 register_web_api。 */
    public synchronized String callPluginWebApi(String pid, String method,
            String endpoint, String paramsJson, String bodyJson) {
        try {
            ensureHost();
            JSONObject msg = new JSONObject();
            msg.put("type", "web_api");
            msg.put("id", (int) (System.currentTimeMillis() % 100000000));
            msg.put("plugin", pid);
            msg.put("method", method);
            msg.put("endpoint", endpoint);
            msg.put("params", paramsJson == null || paramsJson.length() == 0
                    ? new JSONObject() : new JSONObject(paramsJson));
            msg.put("body", bodyJson == null || bodyJson.length() == 0
                    ? new JSONObject() : new JSONObject(bodyJson));
            sendHost(msg);
            long deadline = System.currentTimeMillis() + 30000;
            java.util.List<JSONObject> stash = new java.util.ArrayList<JSONObject>();
            while (System.currentTimeMillis() < deadline) {
                JSONObject r = hostResults.poll(1000, TimeUnit.MILLISECONDS);
                if (r == null) continue;
                if ("web_api_result".equals(r.optString("type"))) {
                    for (JSONObject o : stash) hostResults.offer(o);
                    JSONObject out = new JSONObject();
                    out.put("code", r.optInt("code", 200));
                    out.put("data", r.opt("data"));
                    return out.toString();
                }
                stash.add(r);
            }
            for (JSONObject o : stash) hostResults.offer(o);
            return "{\"code\":504,\"data\":{\"status\":\"error\",\"message\":\"插件 Web API 超时\"}}";
        } catch (Exception e) {
            return "{\"code\":500,\"data\":{\"status\":\"error\",\"message\":\""
                    + String.valueOf(e.getMessage()).replace("\"", "'") + "\"}}";
        }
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
        java.util.List<String> realSpecs = new ArrayList<String>();
        for (String sp : specs) {
            String nm = sp.split("[<>=!~\\[ ]")[0].trim().toLowerCase();
            if (STUB_DEPS.contains(nm)) {
                String msg = sp + " 已有内置纯 Python 替身，不用 pip 安装";
                core.log("[pip] " + msg);
                if (log != null) log.line(msg);
            } else realSpecs.add(sp);
        }
        if (realSpecs.isEmpty()) return;
        specs = realSpecs;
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
                    core.log("[pip] " + line);
                    if (log != null) {
                        try { log.line(line); }
                        catch (RuntimeException e) {
                            if (e.getMessage() != null
                                    && e.getMessage().contains("已取消"))
                                proc.destroy();
                            throw e;
                        }
                    }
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
        return httpGetBytes(url, timeoutMs, null);
    }

    byte[] httpGetBytes(String url, int timeoutMs, Progress progress)
            throws Exception {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            if (!current.startsWith("https://"))
                throw new IOException("下载链接不是 HTTPS，已拒绝");
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "SkyBot/1.0.0");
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
            long totalBytes = c.getContentLength();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            int lastPct = -1;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
                if (progress != null) {
                    int pct = totalBytes > 0
                            ? 5 + (int) (50 * bos.size() / totalBytes) : 20;
                    if (pct != lastPct) {
                        lastPct = pct;
                        prog(progress, "下载插件包", pct,
                                totalBytes > 0
                                ? String.format(java.util.Locale.US,
                                        "下载 %.1f / %.1f MB",
                                        bos.size() / 1048576.0,
                                        totalBytes / 1048576.0)
                                : String.format(java.util.Locale.US,
                                        "已下载 %.1f MB",
                                        bos.size() / 1048576.0));
                    }
                }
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
