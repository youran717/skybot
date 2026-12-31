package com.youran.skybot;
import android.content.*;
import android.net.wifi.WifiManager;
import org.json.*;
import com.youran.skybot.api.MessageEvent;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Core {
    public static Core I;
    public final Context ctx;
    public final SharedPreferences sp;
    public final List<String> logs = Collections.synchronizedList(new ArrayList<String>());
    public final List<String[]> messages = Collections.synchronizedList(new ArrayList<String[]>());
    public final AtomicInteger todayMsg = new AtomicInteger(0);
    public volatile long startAt = 0;
    public volatile boolean running = false;
    public volatile boolean qqConnected = false;
    public volatile String qqSelf = "";
    public volatile boolean wxConnected = false;
    public volatile boolean qqOfficialConnected = false;
    public QqOfficialClient qqOfficial;
    public volatile boolean discordConnected = false;
    public DiscordClient discord;
    // 服务器监听真实状态（同步绑定成功才为 true，失败带中文原因）
    public volatile boolean onebotListening = false;
    public volatile String serverError = "";
    public final List<String> traces = Collections.synchronizedList(new ArrayList<String>());
    final Map<String,Long> dedupeSeen = new ConcurrentHashMap<String,Long>();
    final Map<String,String> dedupePlatform = new ConcurrentHashMap<String,String>();
    final Map<String,List<Long>> rateSeen = new ConcurrentHashMap<String,List<Long>>();
    volatile Thread taskThread = null;
    public PluginManager pluginManager;
    public McpClient mcp;
    public WeixinClient weixin;
    final List<WsConn> clients = Collections.synchronizedList(new ArrayList<WsConn>());
    volatile WsConn forwardConn = null;
    ServerSocket onebotSock;
    // ---- 多机器人 / 人设库 / 配置文件（AstrBot 式三分）----
    public final List<JSONObject> bots = Collections.synchronizedList(new ArrayList<JSONObject>());
    public final List<JSONObject> personas = Collections.synchronizedList(new ArrayList<JSONObject>());
    public final List<JSONObject> configs = Collections.synchronizedList(new ArrayList<JSONObject>());
    final Map<String,BotRuntime> runtimes = new ConcurrentHashMap<String,BotRuntime>();
    public static class BotRuntime{
        public JSONObject bot;
        public WeixinClient weixin; public QqOfficialClient official; public DiscordClient discord;
        public TelegramClient telegram; public MatrixClient matrix;
        public volatile boolean connected=false, listening=false;
        public volatile String qqSelf="";
        ServerSocket sock; volatile WsConn forward=null; volatile boolean forwardRun=false;
        final List<WsConn> conns=Collections.synchronizedList(new ArrayList<WsConn>());
        BotRuntime(JSONObject b){ bot=b; }
        public String id(){ return bot==null?"":bot.optString("id"); }
        public String platform(){ return bot==null?"":bot.optString("platform"); }
        public String name(){ String n=bot==null?"":bot.optString("name").trim(); return n.length()>0?n:"机器人"; }
        public boolean enabled(){ return bot==null?false:bot.optBoolean("enabled",true); }
    }
    public static String js(JSONObject o,String k,String d){ if(o==null) return d; String v=o.optString(k,d); return v==null?d:v; }
    public static boolean jb(JSONObject o,String k,boolean d){ return o==null?d:o.optBoolean(k,d); }
    public static int ji(JSONObject o,String k,int d){ return o==null?d:o.optInt(k,d); }
    static void jp(JSONObject o,String k,Object v){ try{o.put(k,v);}catch(Exception ignored){} }
    final Map<String, List<String[]>> history = new ConcurrentHashMap<String, List<String[]>>();
    final AtomicLong echoSeq = new AtomicLong(1);

    public static synchronized Core get(Context c){
        if(I==null) I=new Core(c.getApplicationContext());
        return I;
    }
    Core(Context c){
        ctx=c; sp=c.getSharedPreferences("skybot", Context.MODE_PRIVATE);
        // 旧网页管理入口已去掉（App 本身就是界面）：清理旧配置，不报错
        try{
            java.util.Set<String> keepPlugins=new java.util.HashSet<String>(
                java.util.Arrays.asList("ai","help","keyword","remind","welcome","antispam","sensitive"));
            SharedPreferences.Editor ed=null;
            for(String k:new java.util.ArrayList<String>(sp.getAll().keySet())){
                boolean drop=(k.length()==9&&k.charAt(0)=='p'&&k.endsWith("Port"))
                    ||(k.startsWith("wx")&&(k.contains("Send")||k.contains("Enabled")))
                    ||(k.startsWith("plugin_")&&!keepPlugins.contains(k.substring(7)));
                if(drop){ if(ed==null) ed=sp.edit(); ed.remove(k); }
            }
            if(ed!=null) ed.commit();
            Object savedPortObj=sp.getAll().get("onebotPort");
            String savedOnebotPort=savedPortObj==null?null:String.valueOf(savedPortObj);
            if(savedOnebotPort!=null && Integer.parseInt(savedOnebotPort.trim())==6000+199){
                sp.edit().putString("onebotPort","7493").commit();
            }
        }catch(Exception ignored){}
        pluginManager=new PluginManager(this);
        mcp=new McpClient(this);
        migrateStores();
        migrateAstrbotPorts();
        buildRuntimes();
        loadPersisted();
    }
    public String botName(){ String n=cfg("botName","Sky Bot").trim(); return n.length()>0?n:"Sky Bot"; }
    // ---------- 人设库 / 配置文件 / 机器人 存储与迁移 ----------
    List<JSONObject> loadStore(String key){
        List<JSONObject> out=new ArrayList<JSONObject>();
        String raw=cfg(key,"[]");
        try{ JSONArray a=new JSONArray(raw);
            for(int i=0;i<a.length();i++){ JSONObject o=a.optJSONObject(i); if(o!=null) out.add(o); }
        }catch(Exception e){
            // 解析失败绝不直接当空数据覆盖：先把原文备份留底，再走默认
            if(raw!=null&&raw.trim().length()>2)
                sp.edit().putString(key+"_corrupt_backup",raw).commit();
            log("数据读取失败（中文提示："+key+" 解析出错，原文已备份到 "
                +key+"_corrupt_backup，不会被默认数据覆盖）："+e.getMessage());
        }
        return out;
    }
    void saveStore(String key,List<JSONObject> list){
        JSONArray a=new JSONArray();
        String json;
        synchronized(list){ for(JSONObject o:list) a.put(o); json=a.toString(); }
        if(!sp.edit().putString(key,json).commit())
            log("数据保存失败（中文提示："+key+" 写盘失败，检查手机存储空间）");
    }
    /** 退出/切后台时把机器人、人设、配置文件同步落盘。 */
    public void flushPersistence(){
        try{ saveBots(); savePersonas(); saveConfigs(); }catch(Exception ignored){}
    }
    public void saveBots(){ saveStore("botsJson",bots); syncLegacyGlobals(); }
    public void savePersonas(){ saveStore("personasJson",personas); }
    public void saveConfigs(){ saveStore("configsJson",configs); }
    public JSONObject findById(List<JSONObject> list,String id){
        if(id==null) return null;
        synchronized(list){ for(JSONObject o:list) if(id.equals(o.optString("id"))) return o; }
        return null;
    }
    public JSONObject personaById(String id){
        JSONObject o=findById(personas,id);
        if(o==null && !personas.isEmpty()) o=personas.get(0);
        return o;
    }
    public JSONObject configById(String id){
        JSONObject o=findById(configs,id);
        if(o==null && !configs.isEmpty()) o=configs.get(0);
        return o;
    }
    public JSONObject botById(String id){ return findById(bots,id); }
    public BotRuntime runtimeOf(String botId){ return botId==null?null:runtimes.get(botId); }
    public JSONObject configOfBot(JSONObject bot){
        return configById(bot==null?cfg("activeConfigId",""):js(bot,"configId",""));
    }
    public JSONObject personaOfConfig(JSONObject config){
        return personaById(config==null?"":js(config,"personaId",""));
    }
    static String newId(String prefix){
        return prefix+Long.toString(System.currentTimeMillis(),36)
            +Integer.toString(new Random().nextInt(1296),36);
    }
    JSONObject defaultPersonaJson(String id,String name){
        JSONObject o=new JSONObject();
        jp(o,"id",id); jp(o,"name",name);
        jp(o,"prompt",cfg("aiPersona","你是Sky Bot里的AI助手，说话完整、自然、带温度。"));
        jp(o,"ownerCall",cfg("ownerCall","")); jp(o,"wakeWords",cfg("wakeWords",""));
        jp(o,"replyStyle",cfg("replyStyle","")); jp(o,"replyLen",cfg("replyLen","适中"));
        return o;
    }
    JSONObject defaultConfigJson(String id,String name,String personaId){
        JSONObject o=new JSONObject();
        jp(o,"id",id); jp(o,"name",name); jp(o,"personaId",personaId);
        // API 地址/密钥/模型名只在模型提供商页设置，配置文件只存选择
        jp(o,"providerId",firstChatProviderId());
        jp(o,"backupProviderId","");
        jp(o,"visionProviderId",""); jp(o,"imageProviderId","");
        jp(o,"sttProviderId",""); jp(o,"ttsProviderId","");
        jp(o,"rerankProviderId","");
        // 配置文件是最全面的设置集合：人设覆盖项 + 模型全参数都在这里独立存
        JSONObject pe=personaById(personaId);
        jp(o,"ownerCall",pe!=null?js(pe,"ownerCall",cfg("ownerCall","")):cfg("ownerCall",""));
        jp(o,"wakeWords",pe!=null?js(pe,"wakeWords",cfg("wakeWords","")):cfg("wakeWords",""));
        jp(o,"replyStyle",pe!=null?js(pe,"replyStyle",cfg("replyStyle","")):cfg("replyStyle",""));
        jp(o,"replyLen",pe!=null?js(pe,"replyLen",cfg("replyLen","适中")):cfg("replyLen","适中"));
        jp(o,"aiTemp",cfg("aiTemp","0.7")); jp(o,"aiTopP",cfg("aiTopP","1"));
        jp(o,"aiFreqPenalty",cfg("aiFreqPenalty","0"));
        jp(o,"aiPresencePenalty",cfg("aiPresencePenalty","0"));
        jp(o,"aiMaxTokens",cfg("aiMaxTokens","1024"));
        jp(o,"aiRounds",cfg("aiRounds","10")); jp(o,"aiTimeout",cfg("aiTimeout","60"));
        jp(o,"memoryAuto",cfgB("memoryAuto",true));
        jp(o,"pluginsOff",""); jp(o,"groupOnlyAt",cfgB("groupOnlyAt",true));
        jp(o,"dedupeOn",cfgB("dedupeOn",true)); jp(o,"adminOnlyAi",cfgB("adminOnlyAi",false));
        jp(o,"memoryOn",cfgB("memoryOn",true));
        jp(o,"rateUserPerMin",cfgI("rateUserPerMin",0));
        jp(o,"rateGroupPerMin",cfgI("rateGroupPerMin",0));
        jp(o,"antispamLimit",cfgI("antispamLimit",8));
        return o;
    }

    // ---------- 模型提供商（API 只在这里，配置文件只选） ----------
    List<JSONObject> providers(){
        List<JSONObject> out=new ArrayList<JSONObject>();
        try{ JSONArray a=new JSONArray(cfg("providersJson","[]"));
            for(int i=0;i<a.length();i++){ JSONObject o=a.optJSONObject(i);
                if(o!=null) out.add(o); }
        }catch(Exception ignored){}
        return out;
    }
    void saveProviders(List<JSONObject> list){
        JSONArray a=new JSONArray();
        for(JSONObject o:list) a.put(o);
        setCfgCommit("providersJson",a.toString());
    }
    static String providerKind(JSONObject pr){
        String k=js(pr,"kind","chat").trim();
        return k.length()==0?"chat":k;
    }
    JSONObject providerById(String id){
        if(id==null||id.trim().length()==0) return null;
        for(JSONObject pr:providers()) if(id.equals(js(pr,"id",""))) return pr;
        return null;
    }
    String firstChatProviderId(){
        for(JSONObject pr:providers())
            if("chat".equals(providerKind(pr))) return js(pr,"id","");
        return "";
    }
    public JSONObject chatProviderOf(JSONObject config,boolean backup){
        if(config==null) return null;
        return providerById(js(config,backup?"backupProviderId":"providerId",""));
    }
    public String chatModelName(JSONObject config,boolean backup){
        JSONObject pr=chatProviderOf(config,backup);
        if(pr!=null){
            String m=js(pr,"model","").trim();
            return m.length()>0?m:js(pr,"name","未设置");
        }
        String legacy=js(config,backup?"aiModel2":"aiModel","").trim();
        return legacy.length()>0?legacy:"未设置";
    }
    JSONObject ensureChatProvider(List<JSONObject> provs,String base,String key,
            String model,String name,boolean[] changed){
        for(JSONObject pr:provs){
            if(!"chat".equals(providerKind(pr))) continue;
            if(base.equals(js(pr,"base","").trim())
                    && key.equals(js(pr,"key","").trim())
                    && model.equals(js(pr,"model","").trim()))
                return pr;
        }
        JSONObject pr=new JSONObject();
        jp(pr,"id",newId("prov_")); jp(pr,"kind","chat");
        jp(pr,"name",name); jp(pr,"base",base);
        jp(pr,"key",key); jp(pr,"model",model);
        provs.add(pr); changed[0]=true;
        return pr;
    }
    /**
     * 旧版配置文件里的 API 地址/密钥/模型名迁到模型提供商，配置文件只留选择。
     * 幂等：迁完删掉旧字段；导入旧备份后也会再跑，不丢已填的 API。
     */
    void migrateConfigApiToProviders(){
        List<JSONObject> provs=providers();
        boolean[] provChanged={false};
        boolean cfgChanged=false;
        String gBase=cfg("aiBase","").trim(), gKey=cfg("aiKey","").trim();
        String gModel=cfg("aiModel","").trim();
        String gBase2=cfg("aiBase2","").trim(), gKey2=cfg("aiKey2","").trim();
        String gModel2=cfg("aiModel2","").trim();
        String[] idKeys={"providerId","backupProviderId","visionProviderId",
            "imageProviderId","sttProviderId","ttsProviderId","rerankProviderId"};
        synchronized(configs){ for(JSONObject c:configs){
            String cname=js(c,"name","配置文件").trim();
            if(cname.length()==0) cname="配置文件";
            // 主对话模型
            String base=js(c,"aiBase","").trim(), key=js(c,"aiKey","").trim();
            String model=js(c,"aiModel","").trim();
            JSONObject sel=providerByIdIn(provs,js(c,"providerId",""));
            boolean legacyMain=base.length()>0||key.length()>0
                ||(model.length()>0&&sel==null);
            if(legacyMain){
                boolean same=sel!=null&&"chat".equals(providerKind(sel))
                    && base.equals(js(sel,"base","").trim())
                    && key.equals(js(sel,"key","").trim())
                    && model.equals(js(sel,"model","").trim());
                if(!same){
                    JSONObject pr=ensureChatProvider(provs,base,key,model,
                        cname+" · 对话模型",provChanged);
                    jp(c,"providerId",js(pr,"id","")); cfgChanged=true;
                }
            }else if(sel==null&&(gBase.length()>0||gKey.length()>0)){
                JSONObject pr=ensureChatProvider(provs,gBase,gKey,gModel,
                    cname+" · 对话模型",provChanged);
                jp(c,"providerId",js(pr,"id","")); cfgChanged=true;
            }
            // 备用对话模型（旧字段留空时沿用主接口，迁的时候补齐有效值）
            String base2=js(c,"aiBase2","").trim(), key2=js(c,"aiKey2","").trim();
            String model2=js(c,"aiModel2","").trim();
            if(model2.length()>0||base2.length()>0||key2.length()>0){
                String eb=base2.length()>0?base2:(base.length()>0?base:gBase);
                String ek=key2.length()>0?key2:(key.length()>0?key:gKey);
                JSONObject pr=ensureChatProvider(provs,eb,ek,model2,
                    cname+" · 备用模型",provChanged);
                jp(c,"backupProviderId",js(pr,"id","")); cfgChanged=true;
            }else if(providerByIdIn(provs,js(c,"backupProviderId",""))==null
                    &&(gModel2.length()>0||gBase2.length()>0||gKey2.length()>0)
                    && js(c,"backupProviderId","").trim().length()==0
                    && base.length()==0&&key.length()==0&&model.length()==0){
                // 只有旧全局备用、配置文件本身没填过时才补，避免给每个配置硬塞
                String eb=gBase2.length()>0?gBase2:gBase;
                String ek=gKey2.length()>0?gKey2:gKey;
                JSONObject pr=ensureChatProvider(provs,eb,ek,gModel2,
                    cname+" · 备用模型",provChanged);
                jp(c,"backupProviderId",js(pr,"id","")); cfgChanged=true;
            }
            // 指向已删提供商的选择清掉，界面显示未选择，不假装还在
            for(String k:idKeys){
                String v=js(c,k,"").trim();
                if(v.length()>0&&providerByIdIn(provs,v)==null){
                    jp(c,k,""); cfgChanged=true;
                }
            }
            String[] legacy={"aiBase","aiKey","aiModel","aiBase2","aiKey2","aiModel2"};
            for(String k:legacy) if(c.has(k)){ c.remove(k); cfgChanged=true; }
        }}
        if(provChanged[0]) saveProviders(provs);
        if(cfgChanged) saveConfigs();
        // 旧全局 API 字段已迁走，清掉防止以后复活
        if(gBase.length()>0||gKey.length()>0||gModel.length()>0
                ||gBase2.length()>0||gKey2.length()>0||gModel2.length()>0){
            SharedPreferences.Editor e=sp.edit();
            e.remove("aiBase"); e.remove("aiKey"); e.remove("aiModel");
            e.remove("aiBase2"); e.remove("aiKey2"); e.remove("aiModel2");
            e.commit();
        }
        if(provChanged[0]||cfgChanged)
            log("配置文件 API 已迁到模型提供商，配置文件只保留模型选择");
    }
    JSONObject providerByIdIn(List<JSONObject> provs,String id){
        if(id==null||id.trim().length()==0) return null;
        for(JSONObject pr:provs) if(id.equals(js(pr,"id",""))) return pr;
        return null;
    }
    void migrateStores(){
        personas.addAll(loadStore("personasJson"));
        configs.addAll(loadStore("configsJson"));
        bots.addAll(loadStore("botsJson"));
        if(personas.isEmpty()){
            personas.add(defaultPersonaJson("persona_default","默认人设"));
            String[][] old={{"group","群聊人设"},{"admin","管理员人设"}};
            for(String[] x:old){
                String pp=cfg("prof_"+x[0]+"_persona","").trim();
                if(pp.length()>0){
                    JSONObject o=defaultPersonaJson("persona_"+x[0],x[1]);
                    jp(o,"prompt",pp); personas.add(o);
                }
            }
            savePersonas();
        }
        if(configs.isEmpty()){
            configs.add(defaultConfigJson("config_default","默认配置文件","persona_default"));
            String[][] old={{"group","群聊配置文件"},{"admin","管理员配置文件"}};
            for(String[] x:old){
                String m=cfg("prof_"+x[0]+"_model","").trim();
                String off=cfg("prof_"+x[0]+"_pluginsOff","").trim();
                String pp=cfg("prof_"+x[0]+"_persona","").trim();
                if(m.length()>0||off.length()>0||pp.length()>0){
                    JSONObject o=defaultConfigJson("config_"+x[0],x[1],
                        pp.length()>0?"persona_"+x[0]:"persona_default");
                    if(m.length()>0) jp(o,"aiModel",m);
                    jp(o,"pluginsOff",off); configs.add(o);
                }
            }
            saveConfigs();
            setCfgCommit("activeConfigId","config_default");
        }
        // 配置文件归位迁移（只跑一次）：AI 页旧的散落设置迁进每个配置文件，不丢
        if(!cfgB("configFullV1",false)){
            synchronized(configs){ for(JSONObject c:configs){
                JSONObject pe=personaOfConfig(c);
                if(!c.has("ownerCall")) jp(c,"ownerCall",pe!=null?js(pe,"ownerCall",cfg("ownerCall","")):cfg("ownerCall",""));
                if(!c.has("wakeWords")) jp(c,"wakeWords",pe!=null?js(pe,"wakeWords",cfg("wakeWords","")):cfg("wakeWords",""));
                if(!c.has("replyStyle")) jp(c,"replyStyle",pe!=null?js(pe,"replyStyle",cfg("replyStyle","")):cfg("replyStyle",""));
                if(!c.has("replyLen")) jp(c,"replyLen",pe!=null?js(pe,"replyLen",cfg("replyLen","适中")):cfg("replyLen","适中"));
                // 旧版靠 AI 页全局值兜底的空字段，这次补齐进配置文件本身
                if(js(c,"aiBase","").trim().length()==0) jp(c,"aiBase",cfg("aiBase",""));
                if(js(c,"aiKey","").trim().length()==0) jp(c,"aiKey",cfg("aiKey",""));
                if(js(c,"aiModel","").trim().length()==0) jp(c,"aiModel",cfg("aiModel","gpt-4o-mini"));
                if(js(c,"aiBase2","").trim().length()==0) jp(c,"aiBase2",cfg("aiBase2",""));
                if(js(c,"aiKey2","").trim().length()==0) jp(c,"aiKey2",cfg("aiKey2",""));
                if(js(c,"aiModel2","").trim().length()==0) jp(c,"aiModel2",cfg("aiModel2",""));
                if(!c.has("aiTemp")) jp(c,"aiTemp",cfg("aiTemp","0.7"));
                if(!c.has("aiTopP")) jp(c,"aiTopP",cfg("aiTopP","1"));
                if(!c.has("aiFreqPenalty")) jp(c,"aiFreqPenalty",cfg("aiFreqPenalty","0"));
                if(!c.has("aiPresencePenalty")) jp(c,"aiPresencePenalty",cfg("aiPresencePenalty","0"));
                if(!c.has("aiMaxTokens")) jp(c,"aiMaxTokens",cfg("aiMaxTokens","1024"));
                if(!c.has("aiRounds")) jp(c,"aiRounds",cfg("aiRounds","10"));
                if(!c.has("aiTimeout")) jp(c,"aiTimeout",cfg("aiTimeout","60"));
                if(!c.has("memoryAuto")) jp(c,"memoryAuto",cfgB("memoryAuto",true));
            }}
            saveConfigs();
            setCfgBCommit("configFullV1",true);
            log("设置已归位到配置文件：称呼/唤醒词/回复风格/模型参数迁入 "+configs.size()+" 个配置文件");
        }
        migrateConfigApiToProviders();
        if(bots.isEmpty()){
            boolean hasWx=false;
            for(String k:sp.getAll().keySet()) if(k.startsWith("wx_")){ hasWx=true; break; }
            if(hasWx) bots.add(migratedBot("bot_wechat","wechat",botName()+"·微信"));
            bots.add(migratedBot("bot_qq","qq",botName()));
            if(cfgB("qqOfficialOn",false)||cfg("qqOfficialAppId","").trim().length()>0)
                bots.add(migratedBot("bot_qqofficial","qqofficial",botName()+"·QQ官方"));
            if(cfgB("discordOn",false)||cfg("discordToken","").trim().length()>0)
                bots.add(migratedBot("bot_discord","discord",botName()+"·Discord"));
            saveStore("botsJson",bots);
            log("已迁移为多机器人："+bots.size()+" 个机器人、"+personas.size()
                +" 个人设、"+configs.size()+" 个配置文件（原配置保留）");
        }
    }
    JSONObject migratedBot(String id,String platform,String name){
        JSONObject o=new JSONObject();
        jp(o,"id",id); jp(o,"platform",platform); jp(o,"name",name);
        jp(o,"enabled",true); jp(o,"legacy",true);
        jp(o,"avatarPreset",cfgI("avatarPreset",0));
        String bind=cfg("bind_"+platform,"default");
        String cid="config_default";
        if(("group".equals(bind)||"admin".equals(bind))
            && findById(configs,"config_"+bind)!=null) cid="config_"+bind;
        jp(o,"configId",cid);
        if("qq".equals(platform)){
            jp(o,"onebotPort",cfgI("onebotPort",7493));
            jp(o,"onebotReverse",cfgB("onebotReverse",true));
            jp(o,"onebotForward",cfg("onebotForward",""));
            jp(o,"onebotToken",cfg("onebotToken",""));
        }else if("qqofficial".equals(platform)){
            jp(o,"appId",cfg("qqOfficialAppId",""));
            jp(o,"secret",cfg("qqOfficialSecret",""));
            jp(o,"sandbox",cfgB("qqOfficialSandbox",false));
        }else if("discord".equals(platform)){
            jp(o,"discordToken",cfg("discordToken",""));
        }
        return o;
    }
    void syncLegacyGlobals(){
        JSONObject qq=null,off=null,dc=null;
        synchronized(bots){ for(JSONObject b:bots){
            String pf=js(b,"platform","");
            if("qq".equals(pf)&&qq==null) qq=b;
            if("qqofficial".equals(pf)&&off==null) off=b;
            if("discord".equals(pf)&&dc==null) dc=b;
        }}
        SharedPreferences.Editor e=sp.edit();
        if(qq!=null){
            e.putString("onebotPort",String.valueOf(ji(qq,"onebotPort",7493)));
            e.putBoolean("onebotReverse",jb(qq,"onebotReverse",true));
            e.putString("onebotForward",js(qq,"onebotForward",""));
            e.putString("onebotToken",js(qq,"onebotToken",""));
        }
        if(off!=null){
            e.putBoolean("qqOfficialOn",jb(off,"enabled",true));
            e.putString("qqOfficialAppId",js(off,"appId",""));
            e.putString("qqOfficialSecret",js(off,"secret",""));
            e.putBoolean("qqOfficialSandbox",jb(off,"sandbox",false));
        }
        if(dc!=null){
            e.putBoolean("discordOn",jb(dc,"enabled",true));
            e.putString("discordToken",js(dc,"discordToken",""));
        }
        e.commit();
    }
    String wxPrefix(JSONObject bot){
        return jb(bot,"legacy",false)?"":("bot_"+js(bot,"id","")+"_");
    }
    void buildRuntimes(){
        synchronized(bots){ for(JSONObject b:bots) runtimes.put(js(b,"id",""),makeRuntime(b)); }
        syncLegacyFields();
    }
    BotRuntime makeRuntime(final JSONObject bot){
        final BotRuntime rt=new BotRuntime(bot);
        String pf=js(bot,"platform","");
        if("wechat".equals(pf)){
            final String prefix=wxPrefix(bot);
            rt.weixin=new WeixinClient(new WeixinClient.HttpTransport(), new WeixinClient.Storage(){
                public String get(String k,String d){ return cfg(prefix+k,d); }
                public void put(String k,String v){
                    // 登录态同步写盘，退出杀进程不丢；游标高频才异步
                    if(WeixinClient.K_CURSOR.equals(k))
                        sp.edit().putString(prefix+k,v).apply();
                    else sp.edit().putString(prefix+k,v).commit();
                }
                public void remove(String k){ sp.edit().remove(prefix+k).commit(); }
                public void clearLogin(){
                    SharedPreferences.Editor e=sp.edit();
                    for(String k:new ArrayList<String>(sp.getAll().keySet()))
                        if(k.startsWith(prefix+"wx_")) e.remove(k);
                    e.commit();
                }
            }, new WeixinClient.Listener(){
                public void onState(String state,String text){
                    rt.connected=WeixinClient.ST_CONNECTED.equals(state); syncLegacyFields();
                }
                public void onMessage(String senderId,String text,String contextToken,int kind){
                    handleWeixinMessage(rt,senderId,text,contextToken,kind);
                }
                public void log(String s){ Core.this.log("["+rt.name()+"] "+s); }
            });
        }else if("qqofficial".equals(pf)){
            rt.official=new QqOfficialClient(new QqOfficialClient.Listener(){
                public void onState(boolean connected,String text){
                    rt.connected=connected; syncLegacyFields();
                }
                public void onMessage(final boolean group,final String groupOpenId,
                        final String userOpenId,final String msgId,final String content){
                    if(content==null||content.trim().length()==0) return;
                    bumpTodayMsg();
                    log("["+rt.name()+"] QQ官方Bot 收到"+(group?"群@":"私聊")+": "+cut(content,60));
                    new Thread(new Runnable(){public void run(){
                        String reply=dispatchBot(rt.id(),"qqofficial",group?"group":"private",
                            userOpenId,0,content,true,groupOpenId);
                        if(reply!=null&&reply.length()>0){
                            boolean ok=rt.official.reply(group,groupOpenId,userOpenId,msgId,reply);
                            addMsg("["+rt.name()+"] "+(group?"QQ官方群":"QQ官方私聊"),content,reply);
                            if(ok) log("["+rt.name()+"] QQ官方Bot 回复 "+cut(reply,60));
                        }
                    }}).start();
                }
                public void log(String s){ Core.this.log("["+rt.name()+"] "+s); }
            });
        }else if("discord".equals(pf)){
            rt.discord=new DiscordClient(new DiscordClient.Listener(){
                public void onState(boolean connected,String text){
                    rt.connected=connected; syncLegacyFields();
                }
                public void onMessage(final boolean guild,final String channelId,
                        final String userId,final String msgId,final String content,
                        final boolean mentioned){
                    bumpTodayMsg();
                    log("["+rt.name()+"] Discord 收到"+(guild?"频道":"私聊")+": "+cut(content,60));
                    new Thread(new Runnable(){public void run(){
                        String reply=dispatchWithMedia(rt.id(),"discord",guild?"group":"private",
                            userId,0,content,mentioned,channelId,discordSender(rt,channelId));
                        if(reply!=null&&reply.length()>0){
                            boolean ok=rt.discord.reply(channelId,msgId,reply);
                            addMsg("["+rt.name()+"] "+(guild?"Discord频道":"Discord私聊"),content,reply);
                            if(ok) log("["+rt.name()+"] Discord 回复 "+cut(reply,60));
                        }
                    }}).start();
                }
                public void onMedia(final boolean guild,final String channelId,
                        final String userId,final String msgId,final String content,
                        final boolean mentioned,final String kind,final String url,
                        final String filename){
                    bumpTodayMsg();
                    log("["+rt.name()+"] Discord 收到 ["+kind+"]");
                    new Thread(new Runnable(){public void run(){
                        String reply;
                        try{
                            byte[] data=AiMedia.download(url,null);
                            reply=handleMedia(rt.id(),"discord",guild?"group":"private",
                                userId,0,content,mentioned,channelId,kind,data,
                                filename!=null&&filename.length()>0?filename:"voice.ogg",
                                discordSender(rt,channelId));
                        }catch(Exception e){ reply="媒体下载失败："+e.getMessage(); }
                        if(reply!=null&&reply.length()>0)
                            rt.discord.reply(channelId,msgId,reply);
                    }}).start();
                }
                public void log(String s){ Core.this.log("["+rt.name()+"] "+s); }
            });
        }else if("telegram".equals(pf)){
            rt.telegram=new TelegramClient(new TelegramClient.Listener(){
                public void onState(boolean connected,String text){
                    rt.connected=connected; syncLegacyFields();
                }
                public void onMessage(final boolean group,final String chatId,
                        final String userId,final String msgId,final String text,
                        final boolean mentioned,final String kind,final String fileId){
                    bumpTodayMsg();
                    log("["+rt.name()+"] Telegram 收到"+(group?"群":"私聊")
                        +("text".equals(kind)?": "+cut(text,60):" ["+kind+"]"));
                    new Thread(new Runnable(){public void run(){
                        final MediaSender sender=new MediaSender(){
                            public boolean sendImage(byte[] img,String cap){
                                return rt.telegram.sendPhoto(chatId,img,cap); }
                            public boolean sendVoice(byte[] a){
                                return rt.telegram.sendVoice(chatId,a); }
                        };
                        String reply;
                        if("text".equals(kind)){
                            reply=dispatchWithMedia(rt.id(),"telegram",
                                group?"group":"private",userId,0,text,mentioned,chatId,sender);
                        }else{
                            try{
                                byte[] data=rt.telegram.download(fileId);
                                reply=handleMedia(rt.id(),"telegram",
                                    group?"group":"private",userId,0,text,mentioned,chatId,
                                    kind,data,"voice".equals(kind)?"voice.ogg":"image.jpg",sender);
                            }catch(Exception e){ reply="媒体下载失败："+e.getMessage(); }
                        }
                        if(reply!=null&&reply.length()>0){
                            rt.telegram.sendText(chatId,reply);
                            addMsg("["+rt.name()+"] Telegram",text,reply);
                        }
                    }}).start();
                }
                public void log(String s){ Core.this.log("["+rt.name()+"] "+s); }
            });
        }else if("matrix".equals(pf)){
            rt.matrix=new MatrixClient(new MatrixClient.Listener(){
                public void onState(boolean connected,String text){
                    rt.connected=connected; syncLegacyFields();
                }
                public void onMessage(final String roomId,final String sender,
                        final String eventId,final String text,
                        final String kind,final String mxcUrl){
                    bumpTodayMsg();
                    log("["+rt.name()+"] Matrix 收到"
                        +("text".equals(kind)?": "+cut(text,60):" ["+kind+"]"));
                    new Thread(new Runnable(){public void run(){
                        final MediaSender ms=new MediaSender(){
                            public boolean sendImage(byte[] img,String cap){
                                return rt.matrix.sendImage(roomId,img,cap); }
                            public boolean sendVoice(byte[] a){
                                return rt.matrix.sendVoice(roomId,a); }
                        };
                        String reply;
                        if("text".equals(kind)){
                            reply=dispatchWithMedia(rt.id(),"matrix","group",sender,0,
                                text,true,roomId,ms);
                        }else{
                            try{
                                byte[] data=rt.matrix.download(mxcUrl);
                                reply=handleMedia(rt.id(),"matrix","group",sender,0,
                                    "image".equals(kind)?"":text,true,roomId,kind,data,
                                    "voice".equals(kind)?"voice.ogg":"image.jpg",ms);
                            }catch(Exception e){ reply="媒体下载失败："+e.getMessage(); }
                        }
                        if(reply!=null&&reply.length()>0){
                            rt.matrix.sendText(roomId,reply);
                            addMsg("["+rt.name()+"] Matrix",text,reply);
                        }
                    }}).start();
                }
                public void log(String s){ Core.this.log("["+rt.name()+"] "+s); }
            });
        }
        return rt;
    }
    MediaSender discordSender(final BotRuntime rt,final String channelId){
        return new MediaSender(){
            public boolean sendImage(byte[] img,String cap){
                return rt.discord.sendFile(channelId,img,"image.jpg",cap); }
            public boolean sendVoice(byte[] a){
                return rt.discord.sendFile(channelId,a,"voice.mp3",""); }
        };
    }
    BotRuntime firstRuntime(String platform){
        synchronized(bots){ for(JSONObject b:bots)
            if(platform.equals(js(b,"platform",""))) return runtimes.get(js(b,"id","")); }
        return null;
    }
    void syncLegacyFields(){
        BotRuntime wx=firstRuntime("wechat"), qq=firstRuntime("qq"),
            off=firstRuntime("qqofficial"), dc=firstRuntime("discord");
        if(wx!=null&&wx.weixin!=null){ weixin=wx.weixin; wxConnected=wx.connected; }
        if(qq!=null){ qqConnected=qq.connected; qqSelf=qq.qqSelf; onebotListening=qq.listening;
            synchronized(clients){ clients.clear(); clients.addAll(qq.conns); }
            forwardConn=qq.forward; onebotSock=qq.sock; }
        if(off!=null&&off.official!=null){ qqOfficial=off.official; qqOfficialConnected=off.connected; }
        if(dc!=null&&dc.discord!=null){ discord=dc.discord; discordConnected=dc.connected; }
    }
    public int botOnlineCount(){
        int n=0; for(BotRuntime rt:runtimes.values()) if(rt.enabled()&&rt.connected) n++;
        return n;
    }
    public int platformConnectedCount(String platform){
        int n=0;
        synchronized(bots){ for(JSONObject b:bots){
            if(!platform.equals(js(b,"platform",""))) continue;
            BotRuntime rt=runtimes.get(js(b,"id",""));
            if(rt!=null&&rt.connected) n++;
        }}
        return n;
    }
    public int platformBotCount(String platform){
        int n=0;
        synchronized(bots){ for(JSONObject b:bots)
            if(platform.equals(js(b,"platform",""))) n++; }
        return n;
    }
    /** 旧配置 QQ 端口撞 AstrBot 6185/6199、控制台 7473 或旧默认 7474 时迁到 7493 起空闲端口。 */
    void migrateAstrbotPorts(){
        boolean changed=false;
        synchronized(bots){ for(JSONObject b:bots){
            if(!"qq".equals(js(b,"platform",""))) continue;
            int p=ji(b,"onebotPort",7493);
            if(p==6185||p==6199||p==7473||p==7474){ jp(b,"onebotPort",nextOnebotPort()); changed=true; }
        }}
        if(changed){ saveBots(); log("QQ 个人号端口已统一换到 7493 起的端口（避开 6185/6199/7473/7474），LLBot/NapCat 那边记得改填新端口"); }
    }
    public int nextOnebotPort(){
        int p=7493; Set<Integer> used=new HashSet<Integer>();
        synchronized(bots){ for(JSONObject b:bots)
            if("qq".equals(js(b,"platform",""))) used.add(ji(b,"onebotPort",0)); }
        while(used.contains(p)) p++;
        return p;
    }
    public JSONObject createBot(String platform,String configId){
        JSONObject o=new JSONObject();
        String id=newId("bot_");
        jp(o,"id",id); jp(o,"platform",platform);
        String label="wechat".equals(platform)?"微信机器人"
            :"qqofficial".equals(platform)?"QQ官方机器人"
            :"discord".equals(platform)?"Discord机器人"
            :"telegram".equals(platform)?"Telegram机器人"
            :"matrix".equals(platform)?"Matrix机器人":"QQ机器人";
        jp(o,"name",label+(platformBotCount(platform)+1));
        jp(o,"enabled",true); jp(o,"avatarPreset",bots.size()%4);
        jp(o,"configId",configId!=null&&configId.length()>0?configId
            :(configs.isEmpty()?"":js(configs.get(0),"id","")));
        if("qq".equals(platform)){
            jp(o,"onebotPort",nextOnebotPort()); jp(o,"onebotReverse",true);
            jp(o,"onebotForward",""); jp(o,"onebotToken","");
        }
        bots.add(o); saveBots();
        BotRuntime rt=makeRuntime(o); runtimes.put(id,rt); syncLegacyFields();
        if(running) startBotRuntime(rt);
        log("已新建机器人「"+js(o,"name","")+"」");
        return o;
    }
    public JSONObject copyBot(String botId){
        JSONObject src=botById(botId); if(src==null) return null;
        try{
            JSONObject o=new JSONObject(src.toString());
            String id=newId("bot_");
            jp(o,"id",id); jp(o,"name",js(src,"name","机器人")+" 副本");
            jp(o,"enabled",false); jp(o,"legacy",false);
            if("qq".equals(js(o,"platform",""))) jp(o,"onebotPort",nextOnebotPort());
            bots.add(o); saveBots();
            runtimes.put(id,makeRuntime(o)); syncLegacyFields();
            log("已复制机器人「"+js(o,"name","")+"」（默认停用，检查平台账号后再启用）");
            return o;
        }catch(Exception e){ return null; }
    }
    public void deleteBot(String botId){
        JSONObject b=botById(botId); if(b==null) return;
        BotRuntime rt=runtimes.remove(botId);
        if(rt!=null) stopBotRuntime(rt);
        if("wechat".equals(js(b,"platform",""))){
            String prefix=wxPrefix(b);
            SharedPreferences.Editor e=sp.edit();
            for(String k:new ArrayList<String>(sp.getAll().keySet()))
                if(k.startsWith(prefix+"wx_")) e.remove(k);
            e.commit();
        }
        bots.remove(b); saveBots(); syncLegacyFields();
        log("已删除机器人「"+js(b,"name","")+"」");
    }
    public void setBotEnabled(String botId,boolean enabled){
        JSONObject b=botById(botId); if(b==null) return;
        jp(b,"enabled",enabled); saveBots();
        BotRuntime rt=runtimes.get(botId);
        if(rt==null){ rt=makeRuntime(b); runtimes.put(botId,rt); }
        if(running&&enabled) startBotRuntime(rt);
        if(!enabled) stopBotRuntime(rt);
        syncLegacyFields();
    }
    public void applyBotChange(String botId){ applyBotChange(botId,-1); }
    /**
     * 保存机器人改动。QQ 个人号改 WS 端口时先绑新端口、成功才停旧监听：
     * 新端口被占用就回滚到旧端口继续监听，不把机器人弄停。
     * oldPort 为改动前的端口（-1 表示未知/非 QQ）。返回中文错误，null 表示成功。
     */
    public String applyBotChange(String botId,int oldPort){
        BotRuntime rt=runtimes.get(botId);
        JSONObject b=botById(botId);
        if(rt==null&&b!=null){ rt=makeRuntime(b); runtimes.put(botId,rt); }
        boolean qqPortSwitch=b!=null&&"qq".equals(js(b,"platform",""))
            &&oldPort>0&&ji(b,"onebotPort",7493)!=oldPort
            &&jb(b,"onebotReverse",true);
        if(qqPortSwitch&&rt!=null&&rt.enabled()){
            int newPort=ji(b,"onebotPort",7493);
            ServerSocket ns=null;
            try{
                ns=new ServerSocket(); ns.setReuseAddress(true);
                ns.bind(new InetSocketAddress(newPort));
            }catch(Exception e){
                try{ if(ns!=null) ns.close(); }catch(Exception ignored){}
                jp(b,"onebotPort",oldPort);
                saveBots(); syncLegacyFields();
                String err="WS端口 "+newPort+" 被其他程序占用了（"+e.getMessage()
                    +"），已保留旧端口 "+oldPort+" 继续监听，换个端口再试";
                log("["+rt.name()+"] "+err);
                return err;
            }
            if(!running){
                // 服务没启动：试绑确认没被占用就关掉，保存新端口，启动时按它监听
                try{ ns.close(); }catch(Exception ignored){}
                saveBots(); syncLegacyFields();
                log("["+rt.name()+"] WS端口已改为 "+newPort+"，启动 SkyBOT 后按新端口监听");
                return null;
            }
            // 新端口绑成功：换监听，旧连接断开等 LLBot/NapCat 按新地址重连
            ServerSocket oldSock=rt.sock;
            rt.sock=ns; rt.listening=true;
            try{ if(oldSock!=null) oldSock.close(); }catch(Exception ignored){}
            synchronized(rt.conns){ for(WsConn c:rt.conns) c.close(); rt.conns.clear(); }
            rt.connected=rt.forward!=null;
            saveBots();
            final BotRuntime frt=rt; final ServerSocket fsock=ns;
            new Thread(new Runnable(){public void run(){ onebotLoop(frt,fsock); }}).start();
            if(js(b,"onebotForward","").trim().length()>0&&!rt.forwardRun){
                rt.forwardRun=true;
                new Thread(new Runnable(){public void run(){ forwardLoop(frt); }}).start();
            }
            log("["+rt.name()+"] WS端口已切换 "+oldPort+" -> "+newPort
                +"，LLBot / NapCat 反向 WS 地址改填 ws://"+lanIp()+":"+newPort);
            syncLegacyFields();
            return null;
        }
        saveBots();
        if(rt!=null&&running){
            stopBotRuntime(rt);
            if(rt.enabled()) startBotRuntime(rt);
        }
        syncLegacyFields();
        return null;
    }
    public JSONObject createPersona(){
        JSONObject o=defaultPersonaJson(newId("persona_"),"新人设"+(personas.size()+1));
        jp(o,"prompt",""); personas.add(o); savePersonas(); return o;
    }
    public JSONObject copyPersona(String id){
        JSONObject src=findById(personas,id); if(src==null) return null;
        try{ JSONObject o=new JSONObject(src.toString());
            jp(o,"id",newId("persona_")); jp(o,"name",js(src,"name","人设")+" 副本");
            personas.add(o); savePersonas(); return o;
        }catch(Exception e){ return null; }
    }
    public String deletePersona(String id){
        if(personas.size()<=1) return "至少保留一个人设";
        JSONObject p=findById(personas,id); if(p==null) return "人设不存在";
        personas.remove(p);
        String fallback=js(personas.get(0),"id","");
        synchronized(configs){ for(JSONObject c:configs)
            if(id.equals(js(c,"personaId",""))) jp(c,"personaId",fallback); }
        savePersonas(); saveConfigs();
        return null;
    }
    public JSONObject createConfig(){
        // 新建配置文件以第一个现有配置文件为模板（没有散落的全局设置）
        JSONObject o;
        if(!configs.isEmpty()){
            try{ o=new JSONObject(configs.get(0).toString()); }
            catch(Exception e){ o=defaultConfigJson(newId("config_"),"",
                personas.isEmpty()?"":js(personas.get(0),"id","")); }
            jp(o,"id",newId("config_"));
        }else{
            o=defaultConfigJson(newId("config_"),"",
                personas.isEmpty()?"":js(personas.get(0),"id",""));
        }
        jp(o,"name","新配置文件"+(configs.size()+1));
        configs.add(o); saveConfigs(); return o;
    }
    /** 配置文件覆盖人设：配置文件里填了就以配置文件为准，没填用人设本体的。 */
    public String eff(Ctx ctx,String key,String def){
        String v=js(ctx.config,key,"").trim();
        if(v.length()>0) return v;
        v=js(ctx.persona,key,"").trim();
        return v.length()>0?v:def;
    }
    public JSONObject copyConfig(String id){
        JSONObject src=findById(configs,id); if(src==null) return null;
        try{ JSONObject o=new JSONObject(src.toString());
            jp(o,"id",newId("config_")); jp(o,"name",js(src,"name","配置文件")+" 副本");
            configs.add(o); saveConfigs(); return o;
        }catch(Exception e){ return null; }
    }
    public String deleteConfig(String id){
        if(configs.size()<=1) return "至少保留一个配置文件";
        JSONObject c=findById(configs,id); if(c==null) return "配置文件不存在";
        configs.remove(c);
        String fallback=js(configs.get(0),"id","");
        synchronized(bots){ for(JSONObject b:bots)
            if(id.equals(js(b,"configId",""))) jp(b,"configId",fallback); }
        if(id.equals(cfg("activeConfigId",""))) setCfgCommit("activeConfigId",fallback);
        saveConfigs(); saveBots();
        return null;
    }
    void startBotRuntime(final BotRuntime rt){
        if(rt==null||!rt.enabled()) return;
        String pf=rt.platform();
        if("wechat".equals(pf)&&rt.weixin!=null) rt.weixin.startIfLoggedIn();
        else if("qqofficial".equals(pf)&&rt.official!=null)
            rt.official.start(js(rt.bot,"appId",""),js(rt.bot,"secret",""),
                jb(rt.bot,"sandbox",false));
        else if("discord".equals(pf)&&rt.discord!=null)
            rt.discord.start(js(rt.bot,"discordToken",""));
        else if("telegram".equals(pf)&&rt.telegram!=null)
            rt.telegram.start(js(rt.bot,"telegramToken",""));
        else if("matrix".equals(pf)&&rt.matrix!=null)
            rt.matrix.start(js(rt.bot,"matrixServer",""),js(rt.bot,"matrixToken",""));
        else if("qq".equals(pf)){
            if(jb(rt.bot,"onebotReverse",true)&&rt.sock==null){
                int port=ji(rt.bot,"onebotPort",7493);
                try{
                    rt.sock=new ServerSocket(); rt.sock.setReuseAddress(true);
                    rt.sock.bind(new InetSocketAddress(port));
                    rt.listening=true;
                    log("["+rt.name()+"] QQ 个人号连接监听（兼容 OneBot v11） ws://"+lanIp()+":"+port);
                    final ServerSocket fsock=rt.sock;
                    new Thread(new Runnable(){public void run(){ onebotLoop(rt,fsock); }}).start();
                }catch(Exception e){
                    rt.sock=null; rt.listening=false;
                    String err="["+rt.name()+"] QQ 个人号连接端口 "+port
                        +" 监听失败：端口可能被占用（"+e.getMessage()+"）";
                    if(serverError.length()==0) serverError=err;
                    log(err);
                }
            }
            if(js(rt.bot,"onebotForward","").trim().length()>0&&!rt.forwardRun){
                rt.forwardRun=true;
                new Thread(new Runnable(){public void run(){ forwardLoop(rt); }}).start();
            }
        }
        syncLegacyFields();
    }
    void stopBotRuntime(BotRuntime rt){
        if(rt==null) return;
        rt.forwardRun=false;
        if(rt.weixin!=null) rt.weixin.stopKeepingLogin();
        if(rt.official!=null) rt.official.stop();
        if(rt.discord!=null) rt.discord.stop();
        if(rt.telegram!=null) rt.telegram.stop();
        if(rt.matrix!=null) rt.matrix.stop();
        try{ if(rt.sock!=null) rt.sock.close(); }catch(Exception ignored){}
        rt.sock=null; rt.listening=false;
        synchronized(rt.conns){ for(WsConn c:rt.conns) c.close(); rt.conns.clear(); }
        if(rt.forward!=null){ rt.forward.close(); rt.forward=null; }
        rt.connected=false;
        syncLegacyFields();
    }
    public boolean desiredRunning(){ return cfgB("desiredRunning",false); }
    public void setDesiredRunning(boolean v){ setCfgB("desiredRunning",v); }
    void bumpTodayMsg(){
        String today=new SimpleDateFormat("yyyyMMdd",Locale.CHINA).format(new Date());
        if(!today.equals(cfg("msgDay",""))){ setCfg("msgDay",today); todayMsg.set(0); }
        todayMsg.incrementAndGet();
        setCfg("todayMsgCount",String.valueOf(todayMsg.get()));
    }
    void loadPersisted(){
        String today=new SimpleDateFormat("yyyyMMdd",Locale.CHINA).format(new Date());
        if(today.equals(cfg("msgDay",""))) todayMsg.set(cfgI("todayMsgCount",0));
        try{
            JSONArray a=new JSONArray(cfg("msgRecords","[]"));
            synchronized(messages){
                for(int i=0;i<a.length();i++){
                    JSONObject o=a.optJSONObject(i); if(o==null) continue;
                    messages.add(new String[]{o.optString("f"),o.optString("t"),o.optString("r")});
                }
            }
        }catch(Exception ignored){}
    }
    public String wxState(){ BotRuntime r=firstRuntime("wechat"); return r!=null&&r.weixin!=null?r.weixin.state():"disconnected"; }
    public String wxStatusText(){ BotRuntime r=firstRuntime("wechat"); return r!=null&&r.weixin!=null?r.weixin.stateText():"未连接"; }
    // 客户端可能根本没创建（没建该平台机器人/未手动启动）：一律判空，绝不直接调 statusText
    public String qqOfficialStatusText(){
        BotRuntime r=firstRuntime("qqofficial");
        if(r==null||r.official==null) return running?"未创建":"未启动";
        return r.official.statusText();
    }
    public String discordStatusText(){
        BotRuntime r=firstRuntime("discord");
        if(r==null||r.discord==null) return running?"未创建":"未启动";
        return r.discord.statusText();
    }
    String ctxKeyFor(JSONObject bot,String senderId){
        String base=ctxKey(senderId);
        return bot!=null&&!jb(bot,"legacy",false)?("bot_"+js(bot,"id","")+"_"+base):base;
    }
    static String ctxKey(String senderId){
        try{
            byte[] d=MessageDigest.getInstance("SHA-256").digest(senderId.getBytes("UTF-8"));
            StringBuilder sb=new StringBuilder("wx_ctx_");
            for(int i=0;i<8;i++) sb.append(String.format("%02x",d[i]&0xff));
            return sb.toString();
        }catch(Exception e){ return "wx_ctx_"+Math.abs(senderId.hashCode()); }
    }
    // 配置读取容错：旧版本若把布尔/数字存成字符串（或反过来），不能让启动直接崩
    public String cfg(String k,String d){
        try{ String v=sp.getString(k,d); return v==null?d:v; }
        catch(ClassCastException e){
            Object v=sp.getAll().get(k);
            return v==null?d:String.valueOf(v);
        }
    }
    public boolean cfgB(String k,boolean d){
        try{ return sp.getBoolean(k,d); }
        catch(ClassCastException e){
            Object v=sp.getAll().get(k);
            if(v instanceof Boolean) return (Boolean)v;
            if(v!=null){
                String t=String.valueOf(v).trim();
                if("true".equalsIgnoreCase(t)||"1".equals(t)) return true;
                if("false".equalsIgnoreCase(t)||"0".equals(t)) return false;
            }
            return d;
        }
    }
    public int cfgI(String k,int d){
        try{ return Integer.parseInt(cfg(k,String.valueOf(d)).trim()); }
        catch(Exception e){ return d; }
    }
    // 重要配置同步写盘：apply 异步写在退出杀进程时可能丢，表现为重进数据消失。
    // 只有高频统计/缓存走 apply。
    static boolean volatileKey(String k){
        return k.startsWith("token")||k.startsWith("wx_ctx_")
            ||k.endsWith("_wx_get_updates_buf")||"wx_get_updates_buf".equals(k)
            ||"msgRecords".equals(k)||"sessionsJson".equals(k)
            ||"todayMsgCount".equals(k)||"msgDay".equals(k)
            ||k.startsWith("releasesCache");
    }
    public void setCfg(String k,String v){
        if(volatileKey(k)) sp.edit().putString(k,v).apply();
        else sp.edit().putString(k,v).commit();
    }
    public void setCfgB(String k,boolean v){ sp.edit().putBoolean(k,v).commit(); }
    /** 同步写盘：首次流程标记等不能丢的状态用这个，杀进程也不丢。 */
    public void setCfgBCommit(String k,boolean v){ sp.edit().putBoolean(k,v).commit(); }
    public void setCfgCommit(String k,String v){ sp.edit().putString(k,v).commit(); }

    public void log(String s){
        String level=cfg("logLevel","全部");
        if("仅错误".equals(level)
                && !(s.contains("失败")||s.contains("错误")||s.contains("异常")
                     ||s.contains("崩溃"))) return;
        if("重要".equals(level) && s.contains("[debug]")) return;
        String t=new SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new Date());
        String line="["+t+"] "+s;
        synchronized(logs){ logs.add(line); while(logs.size()>500) logs.remove(0); }
        if(cfgB("fileLog",true)){
            try{
                File f=new File(ctx.getExternalFilesDir(null),"skybot.log");
                FileWriter w=new FileWriter(f,true); w.write(line+"\n"); w.close();
            }catch(Exception ignored){}
        }
    }
    /** 网络设置：HTTP 代理（系统属性，重启完全生效）。 */
    public void applyNetworkSettings(){
        String proxy=cfg("httpProxy","").trim();
        try{
            if(proxy.length()==0){
                System.clearProperty("http.proxyHost");
                System.clearProperty("http.proxyPort");
                System.clearProperty("https.proxyHost");
                System.clearProperty("https.proxyPort");
            }else{
                int i=proxy.lastIndexOf(':');
                String host=i>0?proxy.substring(0,i):proxy;
                String port=i>0?proxy.substring(i+1):"8080";
                System.setProperty("http.proxyHost",host);
                System.setProperty("http.proxyPort",port);
                System.setProperty("https.proxyHost",host);
                System.setProperty("https.proxyPort",port);
            }
        }catch(Exception ignored){}
    }
    /** GitHub 镜像前缀：自定义时给 github 下载链接加前缀。 */
    public String githubMirrorUrl(String url){
        if(!"自定义".equals(cfg("githubMirrorMode","不使用"))) return url;
        String m=cfg("githubMirror","").trim();
        if(m.length()==0 || url==null || !url.startsWith("https://github.com/"))
            return url;
        return (m.endsWith("/")?m:m+"/")+url;
    }
    public void addMsg(String from,String text,String reply){
        synchronized(messages){ messages.add(0,new String[]{from,text,reply}); while(messages.size()>100) messages.remove(messages.size()-1); }
        try{
            JSONArray a=new JSONArray();
            synchronized(messages){
                for(String[] m:messages){
                    JSONObject o=new JSONObject();
                    o.put("f",m[0]); o.put("t",cut(m[1]==null?"":m[1],300)); o.put("r",cut(m[2]==null?"":m[2],300));
                    a.put(o);
                }
            }
            setCfg("msgRecords",a.toString());
        }catch(Exception ignored){}
    }
    public String lanIp(){
        try{
            WifiManager wm=(WifiManager)ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int ip=wm.getConnectionInfo().getIpAddress();
            if(ip!=0) return (ip&0xff)+"."+((ip>>8)&0xff)+"."+((ip>>16)&0xff)+"."+((ip>>24)&0xff);
        }catch(Exception ignored){}
        try{
            java.util.Enumeration<java.net.NetworkInterface> ifs=
                java.net.NetworkInterface.getNetworkInterfaces();
            while(ifs.hasMoreElements()){
                java.net.NetworkInterface ni=ifs.nextElement();
                if(!ni.isUp()||ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs=ni.getInetAddresses();
                while(addrs.hasMoreElements()){
                    java.net.InetAddress a=addrs.nextElement();
                    if(a instanceof java.net.Inet4Address&&!a.isLoopbackAddress())
                        return a.getHostAddress();
                }
            }
        }catch(Exception ignored){}
        return "127.0.0.1";
    }
    /** 启动：已启用的机器人适配器（微信长轮询/QQ个人号/QQ官方/Discord）、插件、定时任务调度。App 本身就是界面，不开网页管理入口。 */
    public synchronized void start(){
        if(running) return; running=true; startAt=System.currentTimeMillis();
        serverError=""; onebotListening=false;
        // 机器人服务：各机器人监听端口在 startBotRuntime 里同步绑定，
        // 绑失败带中文原因，不假装运行
        try{
            pluginManager.loadAll();
            synchronized(bots){ for(JSONObject b:bots){
                BotRuntime rt=runtimes.get(js(b,"id",""));
                if(rt!=null) startBotRuntime(rt);
            }}
            startTaskScheduler();
        }catch(RuntimeException e){
            running=false;
            log("SkyBOT启动失败："+e.getMessage());
            throw e;
        }
        log("SkyBOT正在运行");
    }
    public void startDiscord(){
        BotRuntime rt=firstRuntime("discord");
        if(rt!=null) startBotRuntime(rt);
    }
    /** 关闭：停全部连接与调度，保留配置与微信登录态（不清除）。 */
    public synchronized void stop(){
        if(!running){ qqConnected=false; return; }
        running=false; qqConnected=false; wxConnected=false; qqOfficialConnected=false;
        discordConnected=false; onebotListening=false;
        for(BotRuntime rt:new ArrayList<BotRuntime>(runtimes.values())) stopBotRuntime(rt);
        onebotSock=null;
        synchronized(clients){ clients.clear(); }
        forwardConn=null;
        if(taskThread!=null){ taskThread.interrupt(); taskThread=null; }
        pluginManager.unloadAll();
        log("服务已关闭（配置与登录态保留）");
    }
    /** 重启：先完整停止再启动，配置与登录态保留。 */
    public void restart(){
        stop();
        try{Thread.sleep(500);}catch(Exception ignored){}
        start();
    }
    public void startQqOfficial(){
        BotRuntime rt=firstRuntime("qqofficial");
        if(rt!=null) startBotRuntime(rt);
    }
    public String connectionSummary(){
        return "机器人 "+botOnlineCount()+"/"+bots.size()+" 在线"
            +" · 微信"+platformConnectedCount("wechat")+"/"+platformBotCount("wechat")
            +" · QQ个人号"+platformConnectedCount("qq")+"/"+platformBotCount("qq")
            +" · QQ官方"+platformConnectedCount("qqofficial")+"/"+platformBotCount("qqofficial")
            +" · Discord"+platformConnectedCount("discord")+"/"+platformBotCount("discord")
            +" · Telegram"+platformConnectedCount("telegram")+"/"+platformBotCount("telegram")
            +" · Matrix"+platformConnectedCount("matrix")+"/"+platformBotCount("matrix");
    }

    // ---------- OneBot reverse WS server ----------
    void onebotLoop(final BotRuntime rt,final ServerSocket sock){
        try{
            while(running && rt.sock==sock){
                final Socket s=sock.accept();
                new Thread(new Runnable(){public void run(){ handleWsServer(rt,s); }}).start();
            }
        }catch(Exception e){
            // 换端口/停用时旧 socket 被主动关掉，不算监听中断
            if(rt.sock==sock){
                rt.listening=false; syncLegacyFields();
                if(running&&rt.enabled()) log("["+rt.name()+"] QQ 个人号连接监听中断: "+e.getMessage());
            }
        }
    }
    void handleWsServer(final BotRuntime rt,Socket s){
        WsConn conn=null;
        try{
            s.setSoTimeout(0);
            InputStream in=s.getInputStream(); OutputStream out=s.getOutputStream();
            String head=readHttpHead(in);
            String key=headerVal(head,"Sec-WebSocket-Key");
            if(key==null){ s.close(); return; }
            String accept=wsAccept(key);
            String resp="HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+accept+"\r\n\r\n";
            out.write(resp.getBytes("UTF-8")); out.flush();
            conn=new WsConn(s,in,out,false);
            rt.conns.add(conn); rt.connected=true; syncLegacyFields();
            log("["+rt.name()+"] QQ 个人号已连接（OneBot v11 协议） "+s.getInetAddress().getHostAddress());
            String msg;
            while(running && rt.enabled() && (msg=conn.readText())!=null){ onOneBotEvent(rt,conn,msg); }
        }catch(Exception e){ log("["+rt.name()+"] QQ 连接断开: "+e.getMessage()); }
        finally{
            if(conn!=null) rt.conns.remove(conn);
            rt.connected=!rt.conns.isEmpty()||rt.forward!=null; syncLegacyFields();
            try{s.close();}catch(Exception ignored){}
        }
    }
    // ---------- OneBot forward WS client ----------
    void forwardLoop(final BotRuntime rt){
        while(running && rt.forwardRun){
            String url=js(rt.bot,"onebotForward","").trim();
            if(url.length()==0) return;
            try{
                URI u=new URI(url);
                int port=u.getPort()>0?u.getPort():80;
                Socket s=new Socket(u.getHost(),port);
                InputStream in=s.getInputStream(); OutputStream out=s.getOutputStream();
                String key=Base64.getEncoder().encodeToString(randomBytes(16));
                String path=u.getPath()==null||u.getPath().length()==0?"/":u.getPath();
                String req="GET "+path+" HTTP/1.1\r\nHost: "+u.getHost()+":"+port+"\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "+key+"\r\nSec-WebSocket-Version: 13\r\n";
                String tok=js(rt.bot,"onebotToken","").trim();
                if(tok.length()>0) req+="Authorization: Bearer "+tok+"\r\n";
                req+="\r\n"; out.write(req.getBytes("UTF-8")); out.flush();
                readHttpHead(in);
                WsConn conn=new WsConn(s,in,out,true);
                rt.forward=conn; rt.connected=true; syncLegacyFields();
                log("["+rt.name()+"] QQ 正向WS 已连接 "+url);
                String msg;
                while(running && rt.forwardRun && (msg=conn.readText())!=null){ onOneBotEvent(rt,conn,msg); }
            }catch(Exception e){ if(rt.forwardRun) log("["+rt.name()+"] QQ 正向WS 失败，5秒重试: "+e.getMessage()); }
            rt.forward=null; rt.connected=!rt.conns.isEmpty(); syncLegacyFields();
            try{Thread.sleep(5000);}catch(Exception ignored){}
        }
    }
    static byte[] randomBytes(int n){ byte[] b=new byte[n]; new Random().nextBytes(b); return b; }
    static String wsAccept(String key) throws Exception{
        MessageDigest md=MessageDigest.getInstance("SHA-1");
        byte[] d=md.digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("UTF-8"));
        return Base64.getEncoder().encodeToString(d);
    }
    static String readHttpHead(InputStream in) throws Exception{
        ByteArrayOutputStream bos=new ByteArrayOutputStream();
        int state=0,c;
        while((c=in.read())!=-1){
            bos.write(c);
            if(state==0&&c=='\r')state=1; else if(state==1&&c=='\n')state=2;
            else if(state==2&&c=='\r')state=3; else if(state==3&&c=='\n')break; else state=0;
            if(bos.size()>65536) break;
        }
        return bos.toString("UTF-8");
    }
    static String headerVal(String head,String name){
        for(String line:head.split("\r\n")){
            int i=line.indexOf(':');
            if(i>0 && line.substring(0,i).trim().equalsIgnoreCase(name)) return line.substring(i+1).trim();
        }
        return null;
    }
    static class WsConn{
        final Socket sock; final InputStream in; final OutputStream out; final boolean clientMode;
        WsConn(Socket s,InputStream i,OutputStream o,boolean cm){sock=s;in=i;out=o;clientMode=cm;}
        synchronized void sendText(String text){
            try{
                byte[] data=text.getBytes("UTF-8");
                ByteArrayOutputStream bos=new ByteArrayOutputStream();
                bos.write(0x81);
                int maskBit=clientMode?0x80:0;
                if(data.length<126) bos.write(maskBit|data.length);
                else if(data.length<65536){ bos.write(maskBit|126); bos.write((data.length>>8)&0xff); bos.write(data.length&0xff); }
                else { bos.write(maskBit|127); for(int i=7;i>=0;i--) bos.write((int)((data.length>>(8*i))&0xff)); }
                if(clientMode){
                    byte[] mask=randomBytes(4); bos.write(mask);
                    for(int i=0;i<data.length;i++) bos.write(data[i]^mask[i%4]);
                } else bos.write(data);
                out.write(bos.toByteArray()); out.flush();
            }catch(Exception ignored){}
        }
        String readText() throws Exception{
            ByteArrayOutputStream msg=new ByteArrayOutputStream();
            while(true){
                int b0=in.read(); if(b0==-1) return null;
                int b1=in.read(); if(b1==-1) return null;
                boolean fin=(b0&0x80)!=0; int op=b0&0x0f;
                boolean masked=(b1&0x80)!=0; long len=b1&0x7f;
                if(len==126) len=(in.read()<<8)|in.read();
                else if(len==127){ len=0; for(int i=0;i<8;i++) len=(len<<8)|in.read(); }
                byte[] mask=null;
                if(masked){ mask=new byte[4]; readFully(mask); }
                byte[] data=new byte[(int)len]; readFully(data);
                if(masked) for(int i=0;i<data.length;i++) data[i]^=mask[i%4];
                if(op==8) return null;
                if(op==9){ sendFrame(0x8a,data); continue; }
                if(op==10) continue;
                msg.write(data);
                if(fin) return msg.toString("UTF-8");
            }
        }
        synchronized void sendFrame(int first,byte[] data){
            try{
                ByteArrayOutputStream bos=new ByteArrayOutputStream();
                bos.write(first);
                int maskBit=clientMode?0x80:0;
                if(data.length<126) bos.write(maskBit|data.length); else {bos.write(maskBit|126);bos.write((data.length>>8)&0xff);bos.write(data.length&0xff);}
                if(clientMode){ byte[] m=randomBytes(4); bos.write(m); for(int i=0;i<data.length;i++) bos.write(data[i]^m[i%4]); }
                else bos.write(data);
                out.write(bos.toByteArray()); out.flush();
            }catch(Exception ignored){}
        }
        void readFully(byte[] b) throws Exception{
            int off=0; while(off<b.length){ int n=in.read(b,off,b.length-off); if(n==-1) throw new EOFException(); off+=n; }
        }
        void close(){ try{sock.close();}catch(Exception ignored){} }
    }

    // ---------- events & plugins ----------
    // id, 名称, 说明, 分类
    // 内置插件只留核心/群管理，娱乐刷视频类已删（外部 Java 插件市场保留）
    public static final String[][] PLUGINS={
        {"ai","AI 聊天","私聊直接聊，群聊 @机器人、唤醒词或 /ai 开头","ai"},
        {"help","指令帮助","/help 查看全部指令","tool"},
        {"keyword","关键词回复","命中关键词自动回复","tool"},
        {"remind","提醒与定时任务","/提醒 分钟 内容，持久化到定时任务","automation"},
        {"welcome","群欢迎","新人进群自动欢迎（QQ 个人号通知）","group"},
        {"antispam","防刷屏","短时间刷屏自动拦截并提醒","group"},
        {"sensitive","敏感词拦截","命中敏感词不处理或提醒","group"},
    };
    public static final String[][] COMMANDS={
        {"/help","查看全部指令","help"},
        {"/ai 内容","和 AI 聊天（私聊可直接发）","ai"},
        {"/提醒 分钟 内容","定时提醒","remind"},
        {"记住：内容","写入长期记忆","ai"},
        {"/状态","查看机器人状态（管理员）","help"},
        {"/生图 描述","用生图模型生成图片发回","ai"},
        {"/语音 内容","把文字转语音发回","ai"},
        {"/语音回复 开/关","AI 回复同时发语音","ai"},
        {"/技能","查看 Skills","ai"},
        {"/mcp","查看 MCP 工具，/mcp call 工具名 {参数} 调用","ai"},
    };
    public boolean pluginOn(String id){ return cfgB("plugin_"+id, true); }
    boolean pluginOnFor(JSONObject config,String id){
        if(!pluginOn(id)) return false;
        String off=js(config,"pluginsOff","");
        return !(","+off.replace(" ","")+",") .contains(","+id+",");
    }
    /** 一条消息的完整上下文：机器人 -> 配置文件 -> 人设。 */
    public static class Ctx{
        public JSONObject bot,config,persona;
        public String botId="",botName="Sky Bot",scope="";
    }
    /** 平台媒体发送口：生图/语音回复走这里，平台不支持就为 null。 */
    public interface MediaSender{
        boolean sendImage(byte[] img,String caption);
        boolean sendVoice(byte[] audio);
    }
    final ThreadLocal<MediaSender> currentSender=new ThreadLocal<MediaSender>();
    /** 统一分发：带媒体发送口；开了语音回复且配了 TTS 时，文字回复再转语音发一份。 */
    public String dispatchWithMedia(String botId,String platform,String type,String senderId,
            long groupId,String text,boolean mentioned,String groupKey,MediaSender sender){
        currentSender.set(sender);
        try{
            String reply=dispatchBot(botId,platform,type,senderId,groupId,text,mentioned,groupKey);
            if(reply!=null&&reply.length()>0&&sender!=null&&cfgB("voiceReply",false)){
                try{
                    Ctx ctx=resolveCtx(botId,platform);
                    if(AiMedia.has(this,ctx.config,"tts","ttsProviderId")){
                        byte[] audio=AiMedia.tts(this,ctx.config,
                            reply.length()>500?reply.substring(0,500):reply);
                        sender.sendVoice(audio);
                    }
                }catch(Exception e){ log("语音回复失败（文字已发）："+e.getMessage()); }
            }
            return reply;
        }finally{ currentSender.remove(); }
    }
    /** 图片/语音入站：识图/转写后进同一 AI/插件管线。 */
    public String handleMedia(String botId,String platform,String type,String senderId,
            long groupId,String caption,boolean mentioned,String groupKey,
            String kind,byte[] data,String filename,MediaSender sender){
        Ctx ctx=resolveCtx(botId,platform);
        try{
            if("image".equals(kind)){
                if(!AiMedia.has(this,ctx.config,"vision","visionProviderId"))
                    return AiMedia.need("识图");
                String desc=AiMedia.vision(this,ctx.config,data,
                    AiMedia.mimeOf(data,"image/jpeg"),caption);
                log("["+ctx.botName+"] 识图完成："+cut(desc,60));
                String ask=caption!=null&&caption.trim().length()>0?caption.trim():"看看这张图";
                return dispatchWithMedia(botId,platform,type,senderId,groupId,
                    ask+"\n（图片识别结果："+desc+"）",mentioned,groupKey,sender);
            }else{
                if(!AiMedia.has(this,ctx.config,"stt","sttProviderId"))
                    return AiMedia.need("语音转文字");
                String text=AiMedia.stt(this,ctx.config,data,filename);
                if(text.length()==0) return "这条语音没听清，你打字跟我说吧。";
                log("["+ctx.botName+"] 语音转写："+cut(text,60));
                return dispatchWithMedia(botId,platform,type,senderId,groupId,
                    text,mentioned,groupKey,sender);
            }
        }catch(Exception e){
            log("["+ctx.botName+"] 媒体处理失败："+e.getMessage());
            return ("image".equals(kind)?"识图":"语音转文字")
                +"失败（中文提示：检查模型提供商地址/密钥/模型名）："+e.getMessage();
        }
    }
    Ctx resolveCtx(String botId,String platform){
        Ctx c=new Ctx();
        c.bot=botId!=null?botById(botId):null;
        if(c.bot==null&&platform!=null&&!"local".equals(platform)){
            BotRuntime rt=firstRuntime(platform);
            if(rt!=null) c.bot=rt.bot;
        }
        if(c.bot!=null){
            c.botId=js(c.bot,"id","");
            String n=js(c.bot,"name","").trim(); c.botName=n.length()>0?n:botName();
            c.scope=jb(c.bot,"legacy",false)?"":(c.botId+"_");
            c.config=configOfBot(c.bot);
        }else{
            c.botName=botName();
            c.config=configById(cfg("activeConfigId",""));
        }
        c.persona=personaOfConfig(c.config);
        return c;
    }
    public int pluginCount(){ int n=0; for(String[] p:PLUGINS) if(pluginOn(p[0])) n++; return n; }

    void onOneBotEvent(final BotRuntime rt,final WsConn conn,String raw){
        try{
            JSONObject ev=new JSONObject(raw);
            if(ev.has("echo")) return;
            String post=ev.optString("post_type");
            if("meta_event".equals(post)){
                long self=ev.optLong("self_id",0);
                if(self!=0){ rt.qqSelf=String.valueOf(self); syncLegacyFields(); }
                return;
            }
            if("notice".equals(post)){
                if("group_increase".equals(ev.optString("notice_type")) && pluginOn("welcome")){
                    long gid=ev.optLong("group_id",0);
                    long uid=ev.optLong("user_id",0);
                    if(gid!=0 && String.valueOf(uid).equals(rt.qqSelf)) return;
                    String welcome=cfg("welcomeText","欢迎新朋友进群！发 /help 看我能做什么。")
                        .replace("{name}",rt.name());
                    if(gid!=0){ sendOneBot(rt,conn,"group",0,gid,welcome); log("["+rt.name()+"] 群欢迎已发送 群"+gid); }
                }
                return;
            }
            if(!"message".equals(post)) return;
            final String type=ev.optString("message_type","private");
            final long userId=ev.optLong("user_id",0);
            final long groupId=ev.optLong("group_id",0);
            String text=extractText(ev);
            final String[] media=extractMedia(ev); // {kind,urlOrFile}
            if(text.trim().length()==0&&media==null) return;
            bumpTodayMsg();
            String from=("group".equals(type)?"QQ群":"QQ私聊")+" "+userId;
            log("["+rt.name()+"] 收到 "+from+": "+cut(text,60));
            final String ftext=text;
            final boolean mentioned=isMentioned(rt,ev);
            new Thread(new Runnable(){public void run(){
                final MediaSender sender=new MediaSender(){
                    public boolean sendImage(byte[] img,String cap){
                        return sendOneBotMedia(rt,conn,type,userId,groupId,"image",img); }
                    public boolean sendVoice(byte[] a){
                        return sendOneBotMedia(rt,conn,type,userId,groupId,"record",a); }
                };
                String reply;
                if(media!=null){
                    try{
                        byte[] data=AiMedia.download(media[1],null);
                        reply=handleMedia(rt.id(),"qq",type,String.valueOf(userId),groupId,
                            ftext,mentioned||"private".equals(type),String.valueOf(groupId),
                            media[0],data,"voice".equals(media[0])?"voice.amr":"image.jpg",sender);
                    }catch(Exception e){ reply="媒体下载失败："+e.getMessage(); }
                }else{
                    reply=dispatchWithMedia(rt.id(),"qq",type,String.valueOf(userId),groupId,ftext,
                        mentioned,String.valueOf(groupId),sender);
                }
                if(reply!=null && reply.length()>0){
                    sendOneBot(rt,conn,type,userId,groupId,reply);
                    addMsg("["+rt.name()+"] "+("group".equals(type)?"QQ群":"QQ私聊"),ftext,reply);
                    log("["+rt.name()+"] 回复 "+cut(reply,60));
                }
            }}).start();
        }catch(Exception e){ log("["+rt.name()+"] 事件解析失败: "+e.getMessage()); }
    }
    boolean isMentioned(BotRuntime rt,JSONObject ev){
        Object m=ev.opt("message");
        if(m instanceof JSONArray){
            JSONArray a=(JSONArray)m;
            for(int i=0;i<a.length();i++){
                JSONObject seg=a.optJSONObject(i); if(seg==null) continue;
                if("at".equals(seg.optString("type"))){
                    JSONObject d=seg.optJSONObject("data");
                    if(d!=null && rt.qqSelf.length()>0
                        && rt.qqSelf.equals(d.optString("qq",""))) return true;
                }
            }
            return false;
        }
        String raw=ev.optString("raw_message","");
        return rt.qqSelf.length()>0 && raw.contains("[CQ:at,qq="+rt.qqSelf+"]");
    }
    String extractText(JSONObject ev){
        Object m=ev.opt("message");
        if(m instanceof String) return ((String)m).replaceAll("\\[CQ:[^\\]]+\\]","").trim();
        if(m instanceof JSONArray){
            StringBuilder sb=new StringBuilder();
            JSONArray a=(JSONArray)m;
            for(int i=0;i<a.length();i++){
                JSONObject seg=a.optJSONObject(i); if(seg==null) continue;
                if("text".equals(seg.optString("type"))){
                    JSONObject d=seg.optJSONObject("data");
                    if(d!=null) sb.append(d.optString("text"));
                }
            }
            return sb.toString().trim();
        }
        return ev.optString("raw_message","").replaceAll("\\[CQ:[^\\]]+\\]","").trim();
    }
    String[] extractMedia(JSONObject ev){
        Object m=ev.opt("message");
        if(m instanceof JSONArray){
            JSONArray a=(JSONArray)m;
            for(int i=0;i<a.length();i++){
                JSONObject seg=a.optJSONObject(i); if(seg==null) continue;
                String t=seg.optString("type",""); JSONObject d=seg.optJSONObject("data");
                if(d==null) continue;
                String url=d.optString("url","");
                if(url.length()==0&&d.optString("file","").startsWith("http"))
                    url=d.optString("file","");
                if(url.length()==0) continue;
                if("image".equals(t)) return new String[]{"image",url};
                if("record".equals(t)||"voice".equals(t)) return new String[]{"voice",url};
            }
        }
        return null;
    }
    boolean sendOneBotMedia(BotRuntime rt,WsConn conn,String type,long userId,long groupId,
            String segType,byte[] data){
        try{
            JSONObject seg=new JSONObject(); seg.put("type",segType);
            JSONObject d=new JSONObject();
            d.put("file","base64://"+Base64.getEncoder().encodeToString(data));
            seg.put("data",d);
            JSONArray msg=new JSONArray(); msg.put(seg);
            JSONObject params=new JSONObject(); params.put("message",msg);
            String action;
            if("group".equals(type)){ action="send_group_msg"; params.put("group_id",groupId); }
            else { action="send_private_msg"; params.put("user_id",userId); }
            JSONObject req=new JSONObject();
            req.put("action",action); req.put("params",params);
            req.put("echo","yb"+echoSeq.getAndIncrement());
            if(conn!=null) conn.sendText(req.toString());
            else if(rt!=null){
                synchronized(rt.conns){ for(WsConn c:rt.conns) c.sendText(req.toString()); }
                if(rt.forward!=null) rt.forward.sendText(req.toString());
            }
            return true;
        }catch(Exception e){ log("OneBot 发媒体失败: "+e.getMessage()); return false; }
    }
    void sendOneBot(BotRuntime rt,WsConn conn,String type,long userId,long groupId,String text){
        try{
            JSONObject params=new JSONObject();
            params.put("message",text);
            String action;
            if("group".equals(type)){ action="send_group_msg"; params.put("group_id",groupId); }
            else { action="send_private_msg"; params.put("user_id",userId); }
            JSONObject req=new JSONObject();
            req.put("action",action); req.put("params",params); req.put("echo","yb"+echoSeq.getAndIncrement());
            if(conn!=null) conn.sendText(req.toString());
            else if(rt!=null){
                synchronized(rt.conns){ for(WsConn c:rt.conns) c.sendText(req.toString()); }
                if(rt.forward!=null) rt.forward.sendText(req.toString());
            }
        }catch(Exception e){ log("发送失败: "+e.getMessage()); }
    }
    public void sendQQ(String type,long id,String text){
        sendQQBot(null,type,id,text);
    }
    public void sendQQBot(String botId,String type,long id,String text){
        BotRuntime rt=botId!=null?runtimes.get(botId):firstRuntime("qq");
        if(rt==null) return;
        if("group".equals(type)) sendOneBot(rt,null,type,0,id,text);
        else sendOneBot(rt,null,type,id,0,text);
    }
    static String cut(String s,int n){ return s.length()<=n?s:s.substring(0,n)+"…"; }

    public String dispatch(String platform,String type,long userId,long groupId,String text){
        return dispatchEx(platform,type,String.valueOf(userId),groupId,text,true,"");
    }
    public String dispatchEx(String platform,String type,String senderId,long groupId,String text){
        return dispatchEx(platform,type,senderId,groupId,text,true,"");
    }
    /**
     * 入站统一入口：策略（黑白名单/防重复/频率/防刷屏/敏感词/只@回复）
     * 在这里真实生效，并记录 Trace 与会话。groupKey 是平台侧群标识
     * （OneBot 群号或官方 group_openid），用于去重与会话隔离。
     */
    public String dispatchEx(String platform,String type,String senderId,long groupId,
            String text,boolean mentioned,String groupKey){
        return dispatchBot(null,platform,type,senderId,groupId,text,mentioned,groupKey);
    }
    public String dispatchBot(String botId,String platform,String type,String senderId,
            long groupId,String text,boolean mentioned,String groupKey){
        long t0=System.currentTimeMillis();
        String result="无回复"; String reply=null;
        Ctx ctx=resolveCtx(botId,platform);
        try{
            if(!running && !"local".equals(platform)){ result="服务未启动，已忽略"; return null; }
            if(ctx.bot!=null && !jb(ctx.bot,"enabled",true)){
                result="机器人已停用，已忽略"; return null;
            }
            String block=policyCheck(ctx,platform,type,senderId,groupId,groupKey,text,mentioned);
            if(block!=null){
                if(block.startsWith("REPLY:")){ reply=block.substring(6); result="策略提醒"; return reply; }
                result=block; return null;
            }
            String stripped=stripWakeWord(ctx,text.trim());
            reply=dispatchInner(ctx,platform,type,senderId,groupId,stripped,groupKey);
            result=reply!=null&&reply.length()>0?"已回复("+reply.length()+"字)":"无回复";
            return reply;
        }catch(Throwable e){
            result="异常: "+e.getMessage();
            log("["+ctx.botName+"] 消息处理异常（已隔离）: "+e.getMessage());
            return null;
        }finally{
            long ms=System.currentTimeMillis()-t0;
            String time=new SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new Date());
            synchronized(traces){
                traces.add(0,"["+time+"] "+ctx.botName+" "+platform+"/"+type+" "+cut(senderId,18)
                    +" "+ms+"ms "+result+" · "+cut(text==null?"":text.trim(),40));
                while(traces.size()>200) traces.remove(traces.size()-1);
            }
            recordSession(ctx,platform,type,senderId,groupKey,text);
        }
    }
    public String profileFor(String platform){
        Ctx c=resolveCtx(null,platform);
        return c.config==null?"":js(c.config,"id","");
    }
    public String profileName(String id){
        JSONObject c=findById(configs,id);
        if(c!=null) return js(c,"name","配置文件");
        if("group".equals(id)) return "群聊配置文件";
        if("admin".equals(id)) return "管理员配置文件";
        JSONObject d=configById(cfg("activeConfigId",""));
        return d==null?"默认配置文件":js(d,"name","默认配置文件");
    }
    boolean inList(String list,String id){
        if(list==null||id==null||id.length()==0) return false;
        return (","+list.replace(" ","").replace("，",",")+",") .contains(","+id+",");
    }
    public boolean isAdmin(String senderId){ return inList(cfg("adminIds",""),senderId); }
    String stripWakeWord(Ctx ctx,String t){
        for(String w:wakeWords(ctx)){
            if(t.startsWith(w)){
                String rest=t.substring(w.length()).replaceFirst("^[\\s,\uFF0C\uFF1A:]+","");
                return rest.length()>0?rest:t;
            }
        }
        return t;
    }
    public List<String> wakeWords(){ return wakeWords(resolveCtx(null,"local")); }
    public List<String> wakeWords(Ctx ctx){
        List<String> out=new ArrayList<String>();
        String cfgWords=eff(ctx,"wakeWords","");
        for(String w:cfgWords.split("[,，]")){
            String x=w.trim(); if(x.length()>0) out.add(x);
        }
        if(!out.contains(ctx.botName)) out.add(ctx.botName);
        String pn=js(ctx.persona,"name","").trim();
        if(pn.length()>0&&!out.contains(pn)) out.add(pn);
        return out;
    }
    boolean wakeHit(Ctx ctx,String t){
        for(String w:wakeWords(ctx)) if(t.startsWith(w)) return true;
        return false;
    }
    /** 返回 null=放行；REPLY:xxx=回复提醒；其它=拦截原因（只记 Trace）。 */
    String policyCheck(Ctx ctx,String platform,String type,String senderId,long groupId,
            String groupKey,String text,boolean mentioned){
        String t=text==null?"":text.trim();
        boolean group="group".equals(type);
        boolean admin=isAdmin(senderId);
        if(inList(cfg("blacklist",""),senderId)
            || (groupKey!=null&&inList(cfg("blacklist",""),groupKey))
            || (groupId!=0&&inList(cfg("blacklist",""),String.valueOf(groupId))))
            return "黑名单拦截";
        String white=cfg("whitelist","").trim();
        if(white.length()>0 && !admin
            && !inList(white,senderId)
            && !(groupKey!=null&&inList(white,groupKey))
            && !(groupId!=0&&inList(white,String.valueOf(groupId))))
            return "不在白名单，已忽略";
        // 防重复回复：OneBot 与官方 Bot 同群收到同一句话时只回一次。
        // 两边群/用户 ID 体系不同，基础实现按「群聊+文本」在时间窗内跨平台去重。
        if(group && jb(ctx.config,"dedupeOn",cfgB("dedupeOn",true))
            && ("qq".equals(platform)||"qqofficial".equals(platform))){
            String key=ctx.botId+":"+sha1(t);
            long now=System.currentTimeMillis();
            Long prev=dedupeSeen.get(key);
            String prevPlatform=dedupePlatform.get(key);
            dedupeSeen.put(key,now); dedupePlatform.put(key,platform);
            if(prev!=null && prevPlatform!=null && !prevPlatform.equals(platform)
                && now-prev<cfgI("dedupeWindowSec",15)*1000L)
                return "防重复回复：另一路已处理同一条消息";
            if(dedupeSeen.size()>500){ dedupeSeen.clear(); dedupePlatform.clear(); }
        }
        // 频率限制（每人/每群每分钟）
        if(!admin){
            int userLimit=ji(ctx.config,"rateUserPerMin",cfgI("rateUserPerMin",0));
            if(userLimit>0 && overRate("u:"+ctx.botId+":"+platform+":"+senderId,userLimit))
                return "频率限制：该用户本分钟消息过多";
            int groupLimit=ji(ctx.config,"rateGroupPerMin",cfgI("rateGroupPerMin",0));
            if(group && groupLimit>0
                && overRate("g:"+ctx.botId+":"+platform+":"+(groupKey!=null&&groupKey.length()>0?groupKey:String.valueOf(groupId)),groupLimit))
                return "频率限制：该群本分钟消息过多";
        }
        // 防刷屏：10 秒内同人同群超过上限
        if(group && pluginOn("antispam") && !admin){
            int limit=ji(ctx.config,"antispamLimit",cfgI("antispamLimit",8));
            if(limit>0 && overRateWindow("spam:"+ctx.botId+":"+platform+":"+senderId,limit,10000))
                return "REPLY:刷得太快啦，慢一点，我先不回这一条。";
        }
        // 敏感词
        if(pluginOn("sensitive")){
            String words=cfg("sensitiveWords","").trim();
            if(words.length()>0){
                for(String w:words.split("[,，\n]")){
                    String x=w.trim();
                    if(x.length()>0 && t.contains(x)){
                        log("敏感词拦截（"+platform+"）");
                        return cfgB("sensitiveReply",false)
                            ? "REPLY:这条消息含敏感词，已拦截。" : "敏感词拦截";
                    }
                }
            }
        }
        // 群聊触发：只@回复（指令与唤醒词放行）
        if(group && jb(ctx.config,"groupOnlyAt",cfgB("groupOnlyAt",true)) && !mentioned
            && !t.startsWith("/") && !wakeHit(ctx,t) && !cfgB("groupAiAll",false))
            return "群聊未@机器人，已忽略";
        return null;
    }
    boolean overRate(String key,int perMinute){ return overRateWindow(key,perMinute,60000); }
    boolean overRateWindow(String key,int limit,long windowMs){
        long now=System.currentTimeMillis();
        List<Long> list=rateSeen.get(key);
        if(list==null){ list=Collections.synchronizedList(new ArrayList<Long>()); rateSeen.put(key,list); }
        synchronized(list){
            while(!list.isEmpty() && now-list.get(0)>windowMs) list.remove(0);
            list.add(now);
            return list.size()>limit;
        }
    }
    static String sha1(String s){
        try{
            byte[] d=MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            StringBuilder sb=new StringBuilder();
            for(byte b:d) sb.append(String.format("%02x",b&0xff));
            return sb.toString();
        }catch(Exception e){ return String.valueOf(s.hashCode()); }
    }
    void recordSession(Ctx ctx,String platform,String type,String senderId,String groupKey,String text){
        try{
            String id="group".equals(type)
                ? (groupKey!=null&&groupKey.length()>0?groupKey:senderId) : senderId;
            String key=(ctx.scope.length()>0?ctx.botId+":":"")+platform+":"+type+":"+id;
            JSONObject all;
            try{ all=new JSONObject(cfg("sessionsJson","{}")); }catch(Exception e){ all=new JSONObject(); }
            JSONObject o=all.optJSONObject(key);
            if(o==null){ o=new JSONObject(); o.put("count",0); }
            o.put("platform",platform); o.put("type",type); o.put("id",id);
            o.put("sender",senderId);
            o.put("last",cut(text==null?"":text.trim(),80));
            o.put("at",System.currentTimeMillis());
            o.put("count",o.optInt("count",0)+1);
            o.put("profile",ctx.config==null?"":js(ctx.config,"id",""));
            o.put("bot",ctx.botName); o.put("configName",ctx.config==null?"":js(ctx.config,"name",""));
            all.put(key,o);
            if(all.length()>100){
                // 只留最近 100 个会话
                List<String> keys=new ArrayList<String>();
                Iterator<String> it=all.keys();
                while(it.hasNext()) keys.add(it.next());
                final JSONObject allF=all;
                Collections.sort(keys,new Comparator<String>(){
                    public int compare(String a,String b){
                        long ta=0,tb=0;
                        try{ ta=allF.optJSONObject(a).optLong("at",0); }catch(Exception ignored){}
                        try{ tb=allF.optJSONObject(b).optLong("at",0); }catch(Exception ignored){}
                        return ta<tb?-1:(ta>tb?1:0);
                    }});
                for(int i=0;i<keys.size()-100;i++) all.remove(keys.get(i));
            }
            setCfg("sessionsJson",all.toString());
        }catch(Exception ignored){}
    }
    String dispatchInner(Ctx ctx,String platform,String type,String senderId,long groupId,String text,String groupKey){
        String t=text.trim();
        String low=t.toLowerCase(Locale.CHINA);
        // keyword rules
        if(pluginOnFor(ctx.config,"keyword")){
            try{
                JSONArray rules=new JSONArray(cfg("keywordRules","[]"));
                for(int i=0;i<rules.length();i++){
                    JSONObject r=rules.optJSONObject(i);
                    if(r!=null && t.contains(r.optString("k"))) return r.optString("v");
                }
            }catch(Exception ignored){}
        }
        if(pluginOnFor(ctx.config,"help") && (t.equals("/help")||t.equals("帮助")||t.equals("指令"))){
            StringBuilder hb=new StringBuilder(ctx.botName+" 指令：");
            for(String[] c:COMMANDS) if(pluginOnFor(ctx.config,c[2]))
                hb.append("\n").append(c[0]).append(" ").append(c[1]);
            return hb.toString();
        }
        if(t.equals("/状态")){
            if(cfg("adminIds","").trim().length()>0 && !isAdmin(senderId))
                return "这个指令只有管理员能用。";
            return ctx.botName+" 状态："+(running?"运行中":"未启动")+"\n"+connectionSummary()
                +"\n今日消息 "+todayMsg.get()+" · 启用扩展 "+pluginCount()
                +"\n主模型 "+chatModelName(ctx.config,false)
                +(chatProviderOf(ctx.config,true)!=null?" · 备用 "+chatModelName(ctx.config,true):"")
                +"\n配置文件 "+(ctx.config==null?"":js(ctx.config,"name",""))+" · 人设 "+(ctx.persona==null?"":js(ctx.persona,"name",""));
        }
        if(pluginOnFor(ctx.config,"remind") && t.startsWith("/提醒 ")){
            String[] parts=t.split("\\s+",3);
            if(parts.length==3){
                try{
                    int min=Integer.parseInt(parts[1]);
                    if(min<=0||min>60*24*30) return "提醒分钟数要在 1 到 43200 之间。";
                    String targetId="group".equals(type)
                        ? (groupId!=0?String.valueOf(groupId):senderId) : senderId;
                    addTask(System.currentTimeMillis()+min*60000L,"none",parts[2],
                        platform,type,targetId,ctx.botId);
                    return "好，"+min+"分钟后提醒你："+parts[2];
                }catch(Exception e){ return "格式：/提醒 分钟 内容"; }
            }
            return "格式：/提醒 分钟 内容";
        }
        // 测试版新指令：生图/语音/MCP/Skills
        if(t.startsWith("/生图 ")||t.startsWith("/画图 ")){
            String prompt=t.substring(4).trim();
            if(prompt.length()==0) return "格式：/生图 描述";
            try{
                byte[] img=AiMedia.image(this,ctx.config,prompt);
                MediaSender sender=currentSender.get();
                if(sender!=null&&sender.sendImage(img,prompt))
                    return "画好了："+prompt;
                return "图片生成了，但这个平台暂时发不了图片（微信/QQ官方）。换 QQ个人号、Discord、Telegram 或 Matrix 试试。";
            }catch(Exception e){
                return "生图失败（中文提示：检查生图模型提供商地址/密钥/模型名，"
                    +"需要 OpenAI 兼容的 /images/generations 接口）："+e.getMessage();
            }
        }
        if(t.startsWith("/语音回复")){
            String arg=t.substring(5).trim();
            if("开".equals(arg)){ setCfgB("voiceReply",true);
                return AiMedia.has(this,ctx.config,"tts","ttsProviderId")
                    ?"语音回复已开，AI 回复会同时发语音。"
                    :"语音回复已开，但还没配文字转语音模型，先去模型提供商页配。"; }
            if("关".equals(arg)){ setCfgB("voiceReply",false); return "语音回复已关。"; }
            return "当前语音回复："+(cfgB("voiceReply",false)?"开":"关")+"。发 /语音回复 开 或 /语音回复 关";
        }
        if(t.startsWith("/语音 ")){
            String say=t.substring(4).trim();
            if(say.length()==0) return "格式：/语音 内容";
            try{
                byte[] audio=AiMedia.tts(this,ctx.config,say);
                MediaSender sender=currentSender.get();
                if(sender!=null&&sender.sendVoice(audio)) return null;
                return "语音生成了，但这个平台暂时发不了语音。";
            }catch(Exception e){
                return "文字转语音失败（中文提示：检查 TTS 提供商，需要 OpenAI 兼容的 /audio/speech 接口）："+e.getMessage();
            }
        }
        if(t.equals("/技能")||t.equals("/skills")){
            StringBuilder sb=new StringBuilder("Skills（影响 AI 回复方式）：");
            sb.append("\n· 查资料先声明边界：").append(cfgB("skill_search",false)?"开":"关");
            sb.append("\n· 长文总结：").append(cfgB("skill_summary",false)?"开":"关");
            sb.append("\n· 群聊助手：").append(cfgB("skill_group",false)?"开":"关");
            try{
                JSONArray skills=new JSONArray(cfg("skillsJson","[]"));
                for(int i=0;i<skills.length();i++){
                    JSONObject sk=skills.optJSONObject(i); if(sk==null) continue;
                    sb.append("\n· ").append(sk.optString("name","自定义"))
                      .append("：").append(sk.optBoolean("enabled",true)?"开":"关");
                }
            }catch(Exception ignored){}
            sb.append("\n在插件页 Skills 标签里改。");
            return sb.toString();
        }
        if(t.equals("/mcp")||t.startsWith("/mcp ")){
            if(!mcp.configured())
                return "还没配 MCP。去插件页 MCP 标签填连接地址保存，再发 /mcp 看工具。";
            try{
                if(t.equals("/mcp")){
                    JSONArray tools=mcp.tools(true);
                    if(tools.length()==0) return "MCP 已连接，但没有工具。";
                    StringBuilder sb=new StringBuilder("MCP 工具（"+tools.length()+" 个）：");
                    for(int i=0;i<tools.length();i++){
                        JSONObject tool=tools.optJSONObject(i); if(tool==null) continue;
                        sb.append("\n· ").append(tool.optString("name",""))
                          .append(" ").append(cut(tool.optString("description",""),60));
                    }
                    sb.append("\n调用：/mcp call 工具名 {JSON参数}");
                    return sb.toString();
                }
                String rest=t.substring(5).trim();
                if(rest.startsWith("call ")){
                    rest=rest.substring(5).trim();
                    int sp=rest.indexOf(' ');
                    String name=sp<0?rest:rest.substring(0,sp);
                    JSONObject args=new JSONObject();
                    if(sp>=0){ String aj=rest.substring(sp+1).trim();
                        if(aj.length()>0) args=new JSONObject(aj); }
                    return mcp.callTool(name,args);
                }
                return "格式：/mcp 看工具，/mcp call 工具名 {JSON参数}";
            }catch(Exception e){
                return "MCP 调用失败（中文提示：检查地址/令牌，服务要支持 Streamable HTTP）："+e.getMessage();
            }
        }
        // 外部 Python 插件（异常已在 PluginManager 内隔离）
        try{
            String extReply=pluginManager.dispatch(new MessageEvent(
                platform,type,senderId,groupId,t,System.currentTimeMillis(),
                ctx.botId,ctx.botName));
            if(extReply!=null && extReply.trim().length()>0) return extReply;
        }catch(Throwable e){ log("Python插件分发失败（已隔离）："+e.getMessage()); }
        // AI chat
        boolean wantAi=false; String aiText=t;
        if(t.startsWith("/ai ")){ wantAi=true; aiText=t.substring(4).trim(); }
        else if("private".equals(type)) wantAi=true;
        else if("group".equals(type)) wantAi=true; // 已过只@策略，能到这里就是被触发
        if(pluginOnFor(ctx.config,"ai") && wantAi && aiText.length()>0){
            String admin=cfg("adminIds","").trim();
            if(jb(ctx.config,"adminOnlyAi",cfgB("adminOnlyAi",false)) && admin.length()>0 && !(","+admin+",").contains(","+senderId+","))
                return null;
            String session=(ctx.scope.length()>0?ctx.botId+":":"")+platform+":"+type+":"+("group".equals(type)
                ? (groupKey!=null&&groupKey.length()>0?groupKey
                    :(groupId!=0?String.valueOf(groupId):senderId)) : senderId);
            return aiChat(session,aiText,ctx);
        }
        return null;
    }
    // ---------- AI ----------
    public String aiChat(String session,String text){
        return aiChat(session,text,resolveCtx(null,"local"));
    }
    /**
     * AI 聊天：方案可覆盖模型/人设；主模型失败自动切备用模型；
     * Token 用量优先用响应 usage，没有就按字数估算并单独计数标注。
     */
    public String aiChat(String session,String text,Ctx ctx){
        if(!jb(ctx.config,"aiEnabled",true))
            return "AI 总开关已关闭（配置文件里关的），先去配置文件打开再聊。";
        // 长期记忆写入指令
        if(jb(ctx.config,"memoryOn",cfgB("memoryOn",true)) && (text.startsWith("记住：")||text.startsWith("记住:"))){
            String fact=text.substring(3).trim();
            if(fact.length()>0){ memoryAdd(session,fact); return "记住了："+fact; }
        }
        if(cfgB("tokenLimitOn",false)){
            long used=tokenTodayTotal();
            int limit=cfgI("tokenLimit",200000);
            if(limit>0 && used>=limit)
                return "今日 Token 已达上限（"+used+"/"+limit+"），先暂停 AI 回复。去数据页可调整上限。";
        }
        // API 地址/密钥/模型名只在模型提供商页设置，配置文件只选已配好的
        JSONObject prov=chatProviderOf(ctx.config,false);
        String base=prov!=null?js(prov,"base","").trim():js(ctx.config,"aiBase","").trim();
        String key=prov!=null?js(prov,"key","").trim():js(ctx.config,"aiKey","").trim();
        String model=prov!=null?js(prov,"model","").trim():js(ctx.config,"aiModel","").trim();
        if(model.length()==0) model="gpt-4o-mini";
        if(base.length()==0) return "还没选对话模型：先去「模型提供商」页配好对话模型，再到配置文件里选它。";
        String system=buildSystemPrompt(session,ctx,text);
        try{
            String reply=callModel(base,key,model,session,system,text,ctx);
            rememberExchange(session,text,reply,ctx);
            return reply;
        }catch(Exception e){
            log("["+ctx.botName+"] 主模型请求失败: "+e.getMessage());
            JSONObject prov2=chatProviderOf(ctx.config,true);
            String model2=prov2!=null?js(prov2,"model","").trim():js(ctx.config,"aiModel2","").trim();
            String base2=prov2!=null?js(prov2,"base","").trim():js(ctx.config,"aiBase2","").trim();
            String key2=prov2!=null?js(prov2,"key","").trim():js(ctx.config,"aiKey2","").trim();
            if(prov2!=null||model2.length()>0){
                try{
                    String reply=callModel(base2.length()>0?base2:base,
                        key2.length()>0?key2:key,model2,session,system,text,ctx);
                    log("已切换备用模型 "+model2+" 回复");
                    rememberExchange(session,text,reply,ctx);
                    return reply;
                }catch(Exception e2){
                    log("备用模型也失败: "+e2.getMessage());
                    return "AI 请求失败（中文提示：主备模型都连不上，检查地址、密钥、模型名）："
                        +e2.getMessage();
                }
            }
            return "AI 请求失败（中文提示：检查地址、密钥、模型名）："+e.getMessage();
        }
    }
    String buildSystemPrompt(String session,Ctx ctx,String query){
        StringBuilder sb=new StringBuilder();
        sb.append("你的名字是「").append(ctx.botName).append("」。");
        String call=eff(ctx,"ownerCall","");
        if(call.length()>0) sb.append("称呼主人为「").append(call).append("」。");
        String persona=js(ctx.persona,"prompt","").trim();
        if(persona.length()==0) persona="你是Sky Bot里的AI助手，说话完整、自然、带温度。";
        sb.append(persona);
        String len=eff(ctx,"replyLen","适中");
        if("简短".equals(len)) sb.append("回复尽量简短，一两句说清。");
        else if("详细".equals(len)) sb.append("回复可以详细展开，把原因和步骤说完整。");
        String style=eff(ctx,"replyStyle","");
        if(style.length()>0) sb.append("说话风格：").append(style).append("。");
        // Skills：本地技能开关真实影响提示词
        if(cfgB("skill_search",false))
            sb.append("回答需要事实时，先说明你无法实时联网的部分，不编造来源。");
        if(cfgB("skill_summary",false))
            sb.append("用户发长文时先给三行摘要，再展开。");
        if(cfgB("skill_group",false))
            sb.append("群聊里注意提取待办和重要通知，回复简洁。");
        String customSkill=cfg("skillCustom","").trim();
        if(customSkill.length()>0) sb.append("自定义技能说明：").append(customSkill);
        try{
            JSONArray skills=new JSONArray(cfg("skillsJson","[]"));
            for(int i=0;i<skills.length();i++){
                JSONObject sk=skills.optJSONObject(i); if(sk==null) continue;
                if(!sk.optBoolean("enabled",true)) continue;
                String c=sk.optString("content","").trim();
                if(c.length()>0) sb.append("\nSkill「").append(sk.optString("name",""))
                    .append("」：").append(c.length()>1000?c.substring(0,1000):c);
            }
        }catch(Exception ignored){}
        String kbId=js(ctx.config,"kbId","").trim();
        if(kbId.length()>0){
            try{
                JSONArray kbs=new JSONArray(cfg("kbJson","[]"));
                for(int i=0;i<kbs.length();i++){
                    JSONObject kb=kbs.optJSONObject(i);
                    if(kb!=null && kbId.equals(kb.optString("id"))){
                        String content=kb.optString("content","").trim();
                        if(content.length()>0)
                            sb.append("\n知识库资料（优先照着回答，没有的不要编）：\n")
                              .append(kbRetrieve(ctx,query,content));
                        break;
                    }
                }
            }catch(Exception ignored){}
        }
        if(jb(ctx.config,"memoryOn",cfgB("memoryOn",true))){
            String mem=memoryText(session);
            if(mem.length()>0) sb.append("\n关于这个会话的长期记忆：\n").append(mem);
        }
        return sb.toString();
    }
    /** 知识库检索：分段关键词打分取候选，配了重排模型再重排，没配降级关键词顺序。 */
    String kbRetrieve(Ctx ctx,String query,String content){
        String[] parts=content.split("\\n\\s*\\n");
        List<String> chunks=new ArrayList<String>();
        for(String part:parts){
            String x=part.trim(); if(x.length()==0) continue;
            while(x.length()>800){ chunks.add(x.substring(0,800)); x=x.substring(800); }
            if(x.length()>0) chunks.add(x);
        }
        if(chunks.size()<=1)
            return content.length()>4000?content.substring(0,4000):content;
        final String q=query==null?"":query.toLowerCase(Locale.CHINA);
        List<Integer> idx=new ArrayList<Integer>();
        for(int i=0;i<chunks.size();i++) idx.add(i);
        final List<String> ch=chunks;
        Collections.sort(idx,new Comparator<Integer>(){
            public int compare(Integer a,Integer b){
                return score(ch.get(b),q)-score(ch.get(a),q);
            }
            int score(String doc,String query){
                String d=doc.toLowerCase(Locale.CHINA); int sc=0;
                for(int i=0;i+1<query.length();i++)
                    if(d.contains(query.substring(i,i+2))) sc++;
                return sc;
            }
        });
        List<String> cand=new ArrayList<String>();
        for(int i=0;i<Math.min(8,idx.size());i++) cand.add(chunks.get(idx.get(i)));
        List<Integer> order=AiMedia.rerank(this,ctx.config,query,cand);
        StringBuilder sb=new StringBuilder();
        if(order!=null){
            log("知识库重排已生效（"+cand.size()+" 段候选）");
            for(int i=0;i<Math.min(4,order.size());i++)
                sb.append(cand.get(order.get(i))).append("\n\n");
        }else{
            for(int i=0;i<Math.min(4,cand.size());i++)
                sb.append(cand.get(i)).append("\n\n");
        }
        String out=sb.toString().trim();
        return out.length()>4000?out.substring(0,4000):out;
    }
    String callModel(String base,String key,String model,String session,
            String system,String text,Ctx ctx) throws Exception{
        String url=normalizeBase(base)+"/chat/completions";
        JSONArray msgs=new JSONArray();
        if(system.trim().length()>0){
            JSONObject sys=new JSONObject(); sys.put("role","system"); sys.put("content",system); msgs.put(sys);
        }
        List<String[]> hist=history.get(session);
        if(hist==null){ hist=Collections.synchronizedList(new ArrayList<String[]>()); history.put(session,hist); }
        int rounds=ji(ctx.config,"aiRounds",10);
        synchronized(hist){
            int from=Math.max(0,hist.size()-rounds*2);
            for(int i=from;i<hist.size();i++){
                JSONObject m=new JSONObject(); m.put("role",hist.get(i)[0]); m.put("content",hist.get(i)[1]); msgs.put(m);
            }
        }
        JSONObject user=new JSONObject(); user.put("role","user"); user.put("content",text); msgs.put(user);
        JSONObject body=new JSONObject();
        body.put("model",model); body.put("messages",msgs);
        try{body.put("temperature",Double.parseDouble(js(ctx.config,"aiTemp","0.7")));}catch(Exception ignored){}
        try{double tp=Double.parseDouble(js(ctx.config,"aiTopP","1"));
            if(tp>0&&tp<1) body.put("top_p",tp);}catch(Exception ignored){}
        try{double fp=Double.parseDouble(js(ctx.config,"aiFreqPenalty","0"));
            if(fp!=0) body.put("frequency_penalty",fp);}catch(Exception ignored){}
        try{double pp=Double.parseDouble(js(ctx.config,"aiPresencePenalty","0"));
            if(pp!=0) body.put("presence_penalty",pp);}catch(Exception ignored){}
        body.put("max_tokens",ji(ctx.config,"aiMaxTokens",1024));
        boolean useMcp=cfgB("mcpAiTools",false)&&mcp.configured();
        JSONArray allTools=new JSONArray();
        if(useMcp){
            try{
                JSONArray tools=mcp.openAiTools();
                for(int i=0;i<tools.length();i++) allTools.put(tools.opt(i));
            }catch(Exception e){ log("MCP 工具列表获取失败，本轮不用 MCP 工具："+e.getMessage()); useMcp=false; }
        }
        // AstrBot 插件 @filter.llm_tool 注册的工具默认可用
        try{
            JSONArray pluginTools=pluginManager.openAiLlmTools();
            for(int i=0;i<pluginTools.length();i++) allTools.put(pluginTools.opt(i));
        }catch(Exception ignored){}
        boolean useTools=allTools.length()>0;
        if(useTools){ body.put("tools",allTools); body.put("tool_choice","auto"); }
        Map<String,String> headers=new HashMap<String,String>();
        if(key.length()>0){ headers.put("Authorization","Bearer "+key); headers.put("x-api-key",key); }
        String resp=httpPostJson(url,body.toString(),headers,ji(ctx.config,"aiTimeout",60)*1000);
        JSONObject root=new JSONObject(resp);
        JSONObject firstMsg=root.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        JSONArray toolCalls=firstMsg.optJSONArray("tool_calls");
        if(useTools&&toolCalls!=null&&toolCalls.length()>0){
            msgs.put(firstMsg);
            for(int i=0;i<toolCalls.length();i++){
                JSONObject tc=toolCalls.optJSONObject(i); if(tc==null) continue;
                JSONObject fn=tc.optJSONObject("function");
                String name=fn==null?"":fn.optString("name","");
                JSONObject args=new JSONObject();
                try{ String aj=fn==null?"":fn.optString("arguments","");
                    if(aj.trim().length()>0) args=new JSONObject(aj); }catch(Exception ignored){}
                String result;
                boolean isPluginTool=false;
                for(int ti=0;ti<allTools.length();ti++){
                    JSONObject tf=allTools.optJSONObject(ti);
                    JSONObject tfn=tf==null?null:tf.optJSONObject("function");
                    if(tfn!=null&&name.equals(tfn.optString("name"))
                            &&!useMcp) isPluginTool=true;
                }
                // 插件工具与 MCP 同名时优先插件（AstrBot 插件预期）
                try{
                    JSONArray pt=pluginManager.openAiLlmTools();
                    for(int ti=0;ti<pt.length();ti++){
                        JSONObject tf=pt.optJSONObject(ti);
                        JSONObject tfn=tf==null?null:tf.optJSONObject("function");
                        if(tfn!=null&&name.equals(tfn.optString("name")))
                            isPluginTool=true;
                    }
                }catch(Exception ignored){}
                try{
                    if(isPluginTool){ result=pluginManager.callLlmTool(name,args); log("插件 LLM 工具已调用："+name); }
                    else { result=mcp.callTool(name,args); log("MCP 工具已调用："+name); }
                }
                catch(Exception e){ result="工具调用失败："+e.getMessage(); }
                JSONObject tm=new JSONObject();
                tm.put("role","tool"); tm.put("tool_call_id",tc.optString("id",""));
                tm.put("content",result); msgs.put(tm);
            }
            body.put("messages",msgs); body.remove("tools"); body.remove("tool_choice");
            resp=httpPostJson(url,body.toString(),headers,ji(ctx.config,"aiTimeout",60)*1000);
            root=new JSONObject(resp);
            firstMsg=root.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        }
        String reply=firstMsg.optString("content","").trim();
        if(reply.length()==0) reply="（模型没有返回内容）";
        // Token 统计
        JSONObject usage=root.optJSONObject("usage");
        if(usage!=null && (usage.optLong("total_tokens",0)>0
                || usage.optLong("prompt_tokens",0)>0)){
            addTokens(usage.optLong("prompt_tokens",0),
                usage.optLong("completion_tokens",0),false);
        }else{
            addTokens(estimateTokens(system+text),estimateTokens(reply),true);
        }
        synchronized(hist){ hist.add(new String[]{"user",text}); hist.add(new String[]{"assistant",reply});
            while(hist.size()>40) hist.remove(0); }
        return reply;
    }
    static long estimateTokens(String s){
        if(s==null) return 0;
        long n=0;
        for(int i=0;i<s.length();i++) n+=s.charAt(i)>127?1:0; // 中文约1字1token
        long ascii=s.length()-n;
        return Math.max(1,n+ascii/4);
    }
    void tokenDayReset(){
        String today=new SimpleDateFormat("yyyyMMdd",Locale.CHINA).format(new Date());
        if(!today.equals(cfg("tokenDay",""))){
            setCfg("tokenDay",today);
            setCfg("tokenIn","0"); setCfg("tokenOut","0"); setCfg("tokenEst","0");
        }
    }
    synchronized void addTokens(long in,long out,boolean estimated){
        tokenDayReset();
        setCfg("tokenIn",String.valueOf(cfgLong("tokenIn",0)+in));
        setCfg("tokenOut",String.valueOf(cfgLong("tokenOut",0)+out));
        if(estimated) setCfg("tokenEst",String.valueOf(cfgLong("tokenEst",0)+in+out));
    }
    public long cfgLong(String k,long d){
        try{ return Long.parseLong(cfg(k,String.valueOf(d))); }catch(Exception e){ return d; }
    }
    public long tokenTodayTotal(){
        tokenDayReset();
        return cfgLong("tokenIn",0)+cfgLong("tokenOut",0);
    }
    public double tokenTodayCost(){
        double price=0;
        try{ price=Double.parseDouble(cfg("tokenPrice","0")); }catch(Exception ignored){}
        return tokenTodayTotal()/1000.0*price;
    }
    // ---------- 长期记忆（按会话存本机） ----------
    String memoryKey(String session){ return "mem_"+sha1(session).substring(0,16); }
    public void memoryAdd(String session,String fact){
        String k=memoryKey(session);
        String cur=cfg(k,"");
        String line="· "+fact;
        if(cur.contains(line)) return;
        String next=cur.length()==0?(session+"\n"+line):(cur+"\n"+line);
        String[] lines=next.split("\n");
        if(lines.length>31){
            StringBuilder sb=new StringBuilder(lines[0]);
            for(int i=lines.length-30;i<lines.length;i++) sb.append("\n").append(lines[i]);
            next=sb.toString();
        }
        setCfg(k,next);
    }
    void rememberExchange(String session,String user,String reply,Ctx ctx){
        if(!jb(ctx.config,"memoryOn",true)||!jb(ctx.config,"memoryAuto",true)) return;
        // 只存压缩摘要行，不存全文
        memoryAdd(session,"聊过："+cut(user.replace("\n"," "),40));
    }
    public String memoryText(String session){
        String v=cfg(memoryKey(session),"");
        int i=v.indexOf("\n");
        return i>=0?v.substring(i+1):"";
    }
    public List<String[]> memoryList(){
        List<String[]> out=new ArrayList<String[]>();
        for(Map.Entry<String,?> e:sp.getAll().entrySet()){
            if(e.getKey().startsWith("mem_") && e.getValue() instanceof String){
                String v=(String)e.getValue();
                int i=v.indexOf("\n");
                out.add(new String[]{i>=0?v.substring(0,i):e.getKey(),
                    i>=0?v.substring(i+1):v,e.getKey()});
            }
        }
        return out;
    }
    public void memoryClear(String key){
        if(key==null) {
            SharedPreferences.Editor ed=sp.edit();
            for(String k:new ArrayList<String>(sp.getAll().keySet()))
                if(k.startsWith("mem_")) ed.remove(k);
            ed.commit();
        } else sp.edit().remove(key).commit();
    }
    public void clearContext(String session){
        history.remove(session);
    }
    public void clearAllContext(){ history.clear(); }
    public String fetchModels(String baseIn,String keyIn){
        String base=baseIn==null?"":baseIn.trim(); String key=keyIn==null?"":keyIn.trim();
        if(base.length()==0) return "先填接口地址";
        try{
            Map<String,String> h=new HashMap<String,String>();
            if(key.length()>0){ h.put("Authorization","Bearer "+key); h.put("x-api-key",key); }
            String resp=httpGetH(normalizeBase(base)+"/models",h,15000);
            JSONObject root=new JSONObject(resp);
            JSONArray data=root.optJSONArray("data");
            if(data==null) data=root.optJSONArray("models");
            if(data==null) return "返回里没有模型列表："+cut(resp,200);
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<data.length()&&i<50;i++){
                JSONObject m=data.optJSONObject(i);
                if(m!=null) sb.append(m.optString("id",m.optString("name",""))).append("\n");
            }
            return sb.toString().trim();
        }catch(Exception e){ return "获取模型失败："+e.getMessage(); }
    }
    static String normalizeBase(String base){
        String b=base.trim();
        if(!b.startsWith("http://")&&!b.startsWith("https://")) b="https://"+b;
        while(b.endsWith("/")) b=b.substring(0,b.length()-1);
        if(b.endsWith("/chat/completions")) b=b.substring(0,b.length()-"/chat/completions".length());
        if(b.endsWith("/models")) b=b.substring(0,b.length()-"/models".length());
        // host only -> add /v1
        try{
            URI u=new URI(b);
            if(u.getPath()==null||u.getPath().length()<=1) b=b+"/v1";
        }catch(Exception ignored){}
        return b;
    }
    // ---------- HTTP helpers ----------
    String httpGet(String url,int timeout) throws Exception{ return httpGetH(url,null,timeout); }
    String httpGetH(String url,Map<String,String> headers,int timeout) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("User-Agent","Mozilla/5.0 SkyBot/1.0.0");
        if(headers!=null) for(Map.Entry<String,String> e:headers.entrySet()) c.setRequestProperty(e.getKey(),e.getValue());
        return readResp(c);
    }
    String httpPostJson(String url,String body,Map<String,String> headers,int timeout) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("Content-Type","application/json; charset=utf-8");
        c.setRequestProperty("User-Agent","Mozilla/5.0 SkyBot/1.0.0");
        if(headers!=null) for(Map.Entry<String,String> e:headers.entrySet()) c.setRequestProperty(e.getKey(),e.getValue());
        OutputStream os=c.getOutputStream(); os.write(body.getBytes("UTF-8")); os.close();
        return readResp(c);
    }
    String readResp(HttpURLConnection c) throws Exception{
        int code=c.getResponseCode();
        InputStream in=code>=400?c.getErrorStream():c.getInputStream();
        if(in==null) throw new IOException("HTTP "+code);
        ByteArrayOutputStream bos=new ByteArrayOutputStream();
        byte[] buf=new byte[8192]; int n;
        while((n=in.read(buf))!=-1) bos.write(buf,0,n);
        String s=bos.toString("UTF-8");
        if(code>=400) throw new IOException("HTTP "+code+" "+cut(s,200));
        return s;
    }


    // ---------- 定时任务（本地持久化 + 调度执行） ----------
    public JSONArray tasks(){
        try{ return new JSONArray(cfg("tasksJson","[]")); }
        catch(Exception e){ return new JSONArray(); }
    }
    synchronized void saveTasks(JSONArray a){ setCfg("tasksJson",a.toString()); }
    public synchronized String addTask(long atMs,String repeat,String content,
            String platform,String type,String targetId){
        return addTask(atMs,repeat,content,platform,type,targetId,"");
    }
    public synchronized String addTask(long atMs,String repeat,String content,
            String platform,String type,String targetId,String botId){
        JSONArray a=tasks();
        JSONObject o=new JSONObject();
        String id="t"+System.currentTimeMillis();
        try{
            o.put("id",id); o.put("at",atMs); o.put("repeat",repeat);
            o.put("content",content); o.put("platform",platform);
            o.put("type",type); o.put("target",targetId); o.put("botId",botId==null?"":botId);
            o.put("enabled",true); o.put("done",false);
        }catch(Exception ignored){}
        a.put(o); saveTasks(a);
        log("定时任务已创建："+content);
        return id;
    }
    public synchronized void deleteTask(String id){
        JSONArray a=tasks(), out=new JSONArray();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);
            if(o!=null && !id.equals(o.optString("id"))) out.put(o);
        }
        saveTasks(out);
    }
    public synchronized void setTaskEnabled(String id,boolean enabled){
        JSONArray a=tasks();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);
            if(o!=null && id.equals(o.optString("id"))){
                try{ o.put("enabled",enabled); }catch(Exception ignored){}
            }
        }
        saveTasks(a);
    }
    public JSONObject nextTask(){
        JSONArray a=tasks(); JSONObject best=null;
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i); if(o==null) continue;
            if(!o.optBoolean("enabled",true)||o.optBoolean("done",false)) continue;
            if(best==null||o.optLong("at",0)<best.optLong("at",0)) best=o;
        }
        return best;
    }
    void startTaskScheduler(){
        if(taskThread!=null && taskThread.isAlive()) return;
        taskThread=new Thread(new Runnable(){public void run(){
            while(running){
                try{ runDueTasks(); }catch(Exception ignored){}
                try{ Thread.sleep(20000); }catch(InterruptedException e){ return; }
            }
        }},"skybot-tasks");
        taskThread.setDaemon(true);
        taskThread.start();
    }
    synchronized void runDueTasks(){
        JSONArray a=tasks(); boolean changed=false;
        long now=System.currentTimeMillis();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i); if(o==null) continue;
            if(!o.optBoolean("enabled",true)||o.optBoolean("done",false)) continue;
            if(o.optLong("at",0)<=now){
                executeTask(o);
                changed=true;
                try{
                    if("daily".equals(o.optString("repeat"))){
                        long next=o.optLong("at",now);
                        while(next<=now) next+=24*3600*1000L;
                        o.put("at",next);
                    } else o.put("done",true);
                }catch(Exception ignored){}
            }
        }
        if(changed) saveTasks(a);
    }
    public void executeTaskNow(String id){
        JSONArray a=tasks();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);
            if(o!=null && id.equals(o.optString("id"))) executeTask(o);
        }
    }
    void executeTask(JSONObject o){
        String content=o.optString("content");
        String platform=o.optString("platform","local");
        String type=o.optString("type","private");
        String target=o.optString("target","");
        String text="提醒："+content;
        log("执行定时任务："+content+" -> "+platform);
        try{
            String taskBot=o.optString("botId","");
            if("qq".equals(platform)){
                sendQQBot(taskBot.length()>0?taskBot:null,type,Long.parseLong(target),text);
            } else if("wechat".equals(platform)){
                BotRuntime wrt=taskBot.length()>0?runtimes.get(taskBot):firstRuntime("wechat");
                if(wrt!=null&&wrt.weixin!=null)
                    wrt.weixin.sendText(target,cfg(ctxKeyFor(wrt.bot,target),""),text);
                else notifyLocal(botName()+" 定时任务",content+"（微信机器人不存在，已改为本机通知）");
            } else if("qqofficial".equals(platform)){
                // 官方 Bot 是被动回复，主动推送受平台限制：只能通知本机
                notifyLocal(botName()+" 定时任务",content+"（官方Bot不能主动推送，已改为本机通知）");
            } else {
                notifyLocal(botName()+" 定时任务",content);
            }
        }catch(Exception e){
            log("定时任务发送失败，改本机通知："+e.getMessage());
            notifyLocal(botName()+" 定时任务",content);
        }
        addMsg("定时任务",content,text);
    }
    public void notifyLocal(String title,String text){
        try{
            android.app.NotificationManager nm=(android.app.NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if(android.os.Build.VERSION.SDK_INT>=26){
                android.app.NotificationChannel ch=new android.app.NotificationChannel(
                    "bot_task",botName()+" 任务",android.app.NotificationManager.IMPORTANCE_DEFAULT);
                nm.createNotificationChannel(ch);
            }
            Intent pi=new Intent(ctx,MainActivity.class);
            android.app.PendingIntent pending=android.app.PendingIntent.getActivity(
                ctx,2,pi,android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.Notification.Builder b=android.os.Build.VERSION.SDK_INT>=26
                ? new android.app.Notification.Builder(ctx,"bot_task")
                : new android.app.Notification.Builder(ctx);
            nm.notify((int)(System.currentTimeMillis()%100000),
                b.setContentTitle(title).setContentText(text)
                 .setSmallIcon(android.R.drawable.sym_def_app_icon)
                 .setContentIntent(pending).setAutoCancel(true).build());
        }catch(Exception ignored){}
    }

    // ---------- 备份 / 恢复（排除密钥与登录态） ----------
    static boolean isSecretKey(String k){
        if(k.startsWith("wx_")||k.contains("_wx_")) return true;
        if("botsJson".equals(k)||"configsJson".equals(k)||"providersJson".equals(k)) return true;
        // 管理员账号（用户名/盐/哈希）不进备份：不泄露哈希，也不能用备份覆盖本机账号
        if(k.startsWith("admin")) return true;
        String[] secret={"aiKey","aiKey2","onebotToken","qqOfficialSecret","mcpToken",
            "msgRecords","sessionsJson"};
        for(String x:secret) if(x.equals(k)) return true;
        String low=k.toLowerCase(Locale.CHINA);
        return low.endsWith("secret")||low.endsWith("apikey");
    }
    public String exportBackup(){
        try{
            JSONObject root=new JSONObject();
            root.put("app","skybot"); root.put("version",APP_VERSION);
            root.put("exportedAt",new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA).format(new Date()));
            JSONObject conf=new JSONObject();
            for(Map.Entry<String,?> e:sp.getAll().entrySet()){
                if(isSecretKey(e.getKey())) continue;
                Object v=e.getValue();
                if(v instanceof String||v instanceof Boolean
                    ||v instanceof Integer||v instanceof Long||v instanceof Float)
                    conf.put(e.getKey(),v);
            }
            root.put("config",conf);
            root.put("personas",new JSONArray(cfg("personasJson","[]")));
            root.put("botsSafe",sanitizeStore(bots,new String[]{"secret","discordToken","onebotToken","telegramToken","matrixToken"}));
            root.put("configsSafe",sanitizeStore(configs,new String[]{"aiKey","aiKey2","aiBase","aiModel","aiBase2","aiModel2"}));
            root.put("providersSafe",sanitizeStore(providers(),new String[]{"key"}));
            setCfg("lastBackupAt",root.optString("exportedAt"));
            return root.toString(2);
        }catch(Exception e){ return "{\"error\":\"导出失败："+e.getMessage()+"\"}"; }
    }
    JSONArray sanitizeStore(List<JSONObject> list,String[] secretFields){
        JSONArray a=new JSONArray();
        synchronized(list){ for(JSONObject o:list){
            try{ JSONObject c=new JSONObject(o.toString());
                for(String f:secretFields) c.remove(f);
                a.put(c);
            }catch(Exception ignored){}
        }}
        return a;
    }
    public String importBackup(String json){
        try{
            JSONObject root=new JSONObject(json);
            JSONObject conf=root.optJSONObject("config");
            if(conf==null) return "导入失败：这不是Sky Bot备份文件（缺少 config）";
            SharedPreferences.Editor ed=sp.edit();
            int n=0;
            Iterator<String> it=conf.keys();
            while(it.hasNext()){
                String k=it.next();
                if(isSecretKey(k)) continue;
                Object v=conf.opt(k);
                if(v instanceof Boolean) ed.putBoolean(k,(Boolean)v);
                else if(v instanceof Number) ed.putString(k,String.valueOf(v));
                else if(v instanceof String) ed.putString(k,(String)v);
                else continue;
                n++;
            }
            ed.commit();
            JSONArray ps=root.optJSONArray("personas");
            if(ps!=null&&ps.length()>0){ setCfgCommit("personasJson",ps.toString());
                personas.clear(); personas.addAll(loadStore("personasJson")); }
            JSONArray pv=root.optJSONArray("providersSafe");
            if(pv!=null&&pv.length()>0&&providers().isEmpty())
                setCfgCommit("providersJson",pv.toString());
            JSONArray cs=root.optJSONArray("configsSafe");
            if(cs!=null&&cs.length()>0){ setCfgCommit("configsJson",cs.toString());
                configs.clear(); configs.addAll(loadStore("configsJson")); }
            migrateConfigApiToProviders();
            JSONArray bs=root.optJSONArray("botsSafe");
            if(bs!=null&&bs.length()>0){
                for(BotRuntime rt:new ArrayList<BotRuntime>(runtimes.values())) stopBotRuntime(rt);
                runtimes.clear();
                setCfgCommit("botsJson",bs.toString());
                bots.clear(); bots.addAll(loadStore("botsJson"));
                buildRuntimes();
                if(running) synchronized(bots){ for(JSONObject b:bots){
                    BotRuntime rt=runtimes.get(js(b,"id",""));
                    if(rt!=null) startBotRuntime(rt);
                }}
            }
            log("备份已导入 "+n+" 项配置（密钥与登录态未包含，需重新填写）");
            return "导入成功：恢复了 "+n+" 项配置。密钥、AppSecret 和登录态不在备份里，需要重新填写/扫码。重启服务后全部生效。";
        }catch(Exception e){ return "导入失败："+e.getMessage(); }
    }

    // ---------- 更新检查（GitHub Release，应用内下载带进度，下载完弹系统安装） ----------
    public static final String APP_VERSION="1.0.2";
    public static final String UPDATE_REPO="youran717/skybot";
    /** 内存/存储统一 GB 一位小数（与 Windows/Linux 口径一致）。 */
    public static String fmtGB(long bytes){
        return String.format(java.util.Locale.US,"%.1f",bytes/1073741824.0);
    }
    String updateRepo(){
        String repo=cfg("updateRepo","").trim();
        if(repo.length()==0) repo=UPDATE_REPO;
        repo=repo.replace("https://github.com/","").replace("http://github.com/","");
        while(repo.endsWith("/")) repo=repo.substring(0,repo.length()-1);
        if(repo.endsWith(".git")) repo=repo.substring(0,repo.length()-4);
        return repo;
    }
    String apkUrlFor(String repo,String tag){
        String ver=tag.replaceFirst("^[vV]","");
        return githubMirrorUrl("https://github.com/"+repo+"/releases/download/"
            +tag+"/skybot-"+ver+".apk");
    }
    static String htmlToText(String s){
        if(s==null) return "";
        s=s.replaceAll("(?i)</(p|h[1-6]|li|ul|ol|div|tr)>","\n")
           .replaceAll("(?i)<br[^>]*>","\n")
           .replaceAll("(?i)<li[^>]*>","· ")
           .replaceAll("<[^>]+>","");
        s=s.replace("&lt;","<").replace("&gt;",">").replace("&quot;","\"")
           .replace("&#39;","'").replace("&apos;","'").replace("&nbsp;"," ")
           .replace("&amp;","&");
        s=s.replaceAll("[ \t]+"," ").replaceAll("\n{3,}","\n\n");
        return s.trim();
    }
    static String xmlTag(String block,String tag){
        java.util.regex.Matcher m=java.util.regex.Pattern.compile(
            "<"+tag+"[^>]*>(.*?)</"+tag+">",java.util.regex.Pattern.DOTALL).matcher(block);
        return m.find()?m.group(1).trim():"";
    }
    /** 主来源：releases.atom 订阅，不吃 api.github.com 未认证限额。 */
    JSONArray fetchReleasesAtom(String repo) throws Exception{
        String xml=httpGet("https://github.com/"+repo+"/releases.atom",15000);
        JSONArray list=new JSONArray();
        java.util.regex.Matcher em=java.util.regex.Pattern.compile(
            "<entry>(.*?)</entry>",java.util.regex.Pattern.DOTALL).matcher(xml);
        while(em.find()){
            String e=em.group(1);
            String id=xmlTag(e,"id");
            String tag=id.substring(id.lastIndexOf('/')+1);
            if(tag.length()==0) continue;
            String title=htmlToText(xmlTag(e,"title"));
            String body=htmlToText(xmlTag(e,"content"));
            if(body.length()>4000) body=body.substring(0,4000);
            boolean pre=tag.toLowerCase().matches(".*(alpha|beta|rc|pre|dev).*");
            JSONObject r=new JSONObject();
            r.put("tag",tag); r.put("name",title.length()>0?title:tag);
            r.put("body",body);
            r.put("published",xmlTag(e,"updated"));
            r.put("prerelease",pre);
            r.put("htmlUrl","https://github.com/"+repo+"/releases/tag/"+tag);
            r.put("apkUrl",apkUrlFor(repo,tag));
            r.put("apkName","skybot-"+tag.replaceFirst("^[vV]","")+".apk");
            r.put("apkSize",0); r.put("apkSha256","");
            list.put(r);
        }
        if(list.length()==0) throw new IOException("empty");
        return list;
    }
    /** 备选来源：GitHub API（未认证有每小时限额，共享 IP 容易 403）。 */
    JSONArray fetchReleasesApi(String repo) throws Exception{
        Map<String,String> h=new HashMap<String,String>();
        h.put("Accept","application/vnd.github+json");
        String resp=httpGetH("https://api.github.com/repos/"+repo+"/releases?per_page=30",h,15000);
        JSONArray arr=new JSONArray(resp);
        JSONArray list=new JSONArray();
        for(int i=0;i<arr.length();i++){
            JSONObject o=arr.optJSONObject(i);
            if(o==null||o.optBoolean("draft",false)) continue;
            String tag=o.optString("tag_name","");
            if(tag.length()==0) continue;
            String apkUrl="",apkName="",apkSha256=""; long apkSize=0;
            JSONArray assets=o.optJSONArray("assets");
            if(assets!=null) for(int j=0;j<assets.length();j++){
                JSONObject a=assets.optJSONObject(j);
                if(a!=null&&a.optString("name","").toLowerCase().endsWith(".apk")){
                    apkUrl=a.optString("browser_download_url","");
                    apkName=a.optString("name","");
                    apkSize=a.optLong("size",0);
                    String digest=a.optString("digest","");
                    if(digest.toLowerCase().startsWith("sha256:"))
                        apkSha256=digest.substring(7).toLowerCase();
                    break;
                }
            }
            String body=o.optString("body","");
            if(body.length()>4000) body=body.substring(0,4000);
            JSONObject r=new JSONObject();
            r.put("tag",tag); r.put("name",o.optString("name",tag));
            r.put("body",body);
            r.put("published",o.optString("published_at",""));
            r.put("prerelease",o.optBoolean("prerelease",false));
            r.put("htmlUrl",o.optString("html_url",""));
            r.put("apkUrl",apkUrl.length()>0?githubMirrorUrl(apkUrl):apkUrlFor(repo,tag));
            r.put("apkName",apkName.length()>0?apkName
                :"skybot-"+tag.replaceFirst("^[vV]","")+".apk");
            r.put("apkSize",apkSize); r.put("apkSha256",apkSha256);
            list.put(r);
        }
        if(list.length()==0) throw new IOException("empty");
        return list;
    }
    /** 应用内下载前补拿 Release 资产的 sha256/size（atom 订阅里没有）。
     *  拿不到就返回空，下载后不校验但会如实提示。 */
    public JSONObject fetchApkAssetInfo(String tag){
        JSONObject out=new JSONObject();
        try{
            String repo=updateRepo();
            Map<String,String> h=new HashMap<String,String>();
            h.put("Accept","application/vnd.github+json");
            String resp=httpGetH("https://api.github.com/repos/"+repo
                +"/releases/tags/"+tag,h,15000);
            JSONObject o=new JSONObject(resp);
            JSONArray assets=o.optJSONArray("assets");
            if(assets!=null) for(int j=0;j<assets.length();j++){
                JSONObject a=assets.optJSONObject(j);
                if(a!=null&&a.optString("name","").toLowerCase().endsWith(".apk")){
                    out.put("apkUrl",githubMirrorUrl(
                        a.optString("browser_download_url","")));
                    out.put("apkName",a.optString("name",""));
                    out.put("apkSize",a.optLong("size",0));
                    String digest=a.optString("digest","");
                    out.put("apkSha256",digest.toLowerCase().startsWith("sha256:")
                        ?digest.substring(7).toLowerCase():"");
                    break;
                }
            }
        }catch(Exception ignored){}
        return out;
    }
    static String friendlyUpdateError(Exception e){
        String m=e==null?"":String.valueOf(e.getMessage());
        if(m.contains("403")||m.toLowerCase().contains("rate limit"))
            return "GitHub 限流了（开 VPN 时共享网络常见）。稍后再试，或关掉 VPN 再检查。";
        if(m.contains("404")) return "仓库或版本不存在，检查更新仓库设置。";
        if(m.contains("empty")) return "仓库还没有发布版本。";
        return "网络连不上 GitHub，检查网络后再试。";
    }
    JSONObject releasesOut(JSONArray all,boolean includePre,boolean cached,String note){
        JSONObject out=new JSONObject();
        try{
            JSONArray list=new JSONArray();
            String latestTag=""; boolean hasNew=false;
            for(int i=0;i<all.length();i++){
                JSONObject r=all.optJSONObject(i);
                if(r==null) continue;
                if(r.optBoolean("prerelease",false)&&!includePre) continue;
                String tag=r.optString("tag","");
                int cmp=PluginManager.compareVersion(tag.replaceFirst("^[vV]",""),APP_VERSION);
                JSONObject c=new JSONObject(r.toString());
                c.put("isNew",cmp>0); c.put("isCurrent",cmp==0);
                list.put(c);
                if(latestTag.length()==0) latestTag=tag;
                if(cmp>0) hasNew=true;
            }
            out.put("state","ok"); out.put("releases",list);
            out.put("latestTag",latestTag); out.put("hasNew",hasNew);
            out.put("cached",cached);
            out.put("message",note==null?"":note);
        }catch(Exception ignored){}
        return out;
    }
    /** 版本列表（更新页）：atom 优先，API 备选，失败显示上次缓存。 */
    public JSONObject fetchReleases(boolean includePre){
        String repo=updateRepo();
        Exception lastErr=null;
        try{
            JSONArray list=fetchReleasesAtom(repo);
            setCfg("releasesCache",list.toString());
            setCfg("releasesCacheAt",String.valueOf(System.currentTimeMillis()));
            return releasesOut(list,includePre,false,"");
        }catch(Exception e){ lastErr=e; }
        try{
            JSONArray list=fetchReleasesApi(repo);
            setCfg("releasesCache",list.toString());
            setCfg("releasesCacheAt",String.valueOf(System.currentTimeMillis()));
            return releasesOut(list,includePre,false,"");
        }catch(Exception e){ lastErr=e; }
        try{
            String cache=cfg("releasesCache","");
            if(cache.length()>2){
                JSONArray list=new JSONArray(cache);
                if(list.length()>0)
                    return releasesOut(list,includePre,true,
                        friendlyUpdateError(lastErr)+"下面是上次检查到的版本。");
            }
        }catch(Exception ignored){}
        JSONObject out=new JSONObject();
        try{
            out.put("state","error"); out.put("releases",new JSONArray());
            out.put("message","检查更新失败："+friendlyUpdateError(lastErr));
        }catch(Exception ignored){}
        return out;
    }
    /** 返回 JSONObject：state=new/latest/error，tag/name/body/apkUrl/htmlUrl/message。 */
    public JSONObject checkAppUpdateInfo(){
        JSONObject out=new JSONObject();
        JSONObject o=fetchReleases(false);
        try{
            JSONArray list=o.optJSONArray("releases");
            if(!"ok".equals(o.optString("state",""))||list==null||list.length()==0){
                out.put("state","error");
                out.put("message",o.optString("message","检查更新失败，稍后再试。"));
                return out;
            }
            JSONObject r=list.optJSONObject(0);
            String tag=r.optString("tag","");
            out.put("tag",tag); out.put("name",r.optString("name",tag));
            out.put("body",r.optString("body",""));
            out.put("htmlUrl",r.optString("htmlUrl",""));
            out.put("apkUrl",r.optString("apkUrl",""));
            out.put("apkName",r.optString("apkName",""));
            out.put("apkSize",r.optLong("apkSize",0));
            out.put("apkSha256",r.optString("apkSha256",""));
            int cmp=PluginManager.compareVersion(tag.replaceFirst("^[vV]",""),APP_VERSION);
            String note=o.optBoolean("cached",false)?"（网络失败，显示上次检查结果）":"";
            if(cmp>0){
                out.put("state","new");
                out.put("message","有新版本 "+tag+"（当前 "+APP_VERSION+"）"+note
                    +"。点「应用内下载安装」直接在 App 里下载，下载完弹系统安装，覆盖安装数据保留。");
            }else{
                out.put("state","latest");
                out.put("message","已是最新版本（当前 "+APP_VERSION+"，仓库最新 "+tag+"）"+note+"。");
            }
        }catch(Exception ignored){
            try{ out.put("state","error"); out.put("message","检查更新失败，稍后再试。"); }
            catch(Exception ignored2){}
        }
        return out;
    }
    public String checkAppUpdate(){
        JSONObject o=checkAppUpdateInfo();
        String m=o.optString("message","");
        if("new".equals(o.optString("state",""))){
            String u=o.optString("apkUrl","");
            if(u.length()==0) u=o.optString("htmlUrl","");
            if(u.length()>0) m+="\n下载："+u;
        }
        return m;
    }

    // ---------- 诊断与会话 ----------
    public String diagnostics(){
        StringBuilder sb=new StringBuilder();
        // 诊断全程兜底：任何一步失败只在结果里写中文原因，绝不闪退
        try{ diagSection(sb,"服务状态",new Runnable(){public void run(){
            sb.append("服务：").append(running?"运行中":"未启动").append("\n");
            sb.append("机器人：").append(botOnlineCount()).append("/").append(bots.size())
              .append(" 在线 · 人设 ").append(personas.size())
              .append(" 个 · 配置文件 ").append(configs.size()).append(" 个\n");
        }}); }catch(Exception ignored){}
        try{ diagSection(sb,"机器人列表",new Runnable(){public void run(){
            synchronized(bots){ for(JSONObject b:bots){
                if(b==null) continue;
                BotRuntime rt=runtimes.get(js(b,"id",""));
                JSONObject c=configOfBot(b); JSONObject pe=personaOfConfig(c);
                sb.append("· ").append(js(b,"name","机器人")).append("（")
                  .append(js(b,"platform","")).append("）")
                  .append(jb(b,"enabled",true)?(rt!=null&&rt.connected?"已连接":"未连接"):"已停用")
                  .append(" · 配置文件 ").append(c==null?"无":js(c,"name",""))
                  .append(" · 人设 ").append(pe==null?"无":js(pe,"name","")).append("\n");
            }}
        }}); }catch(Exception ignored){}
        diagSection(sb,"平台连接",new Runnable(){public void run(){
            sb.append("微信 ClawBot：").append(running?wxStatusText():"未启动").append("\n");
            sb.append("QQ 个人号连接（兼容 OneBot v11）：")
              .append(running?(qqConnected?"已连接":"未连接"):"未启动")
              .append("（反向WS端口 ").append(cfgI("onebotPort",7493)).append("）\n");
            sb.append("QQ 官方 Bot：").append(qqOfficialStatusText()).append("\n");
            sb.append("Discord：").append(discordStatusText()).append("\n");
        }});
        diagSection(sb,"模型配置",new Runnable(){public void run(){
            JSONObject ac=configById(cfg("activeConfigId",""));
            sb.append("试聊配置文件：").append(ac==null?"无":js(ac,"name","")).append("\n");
            JSONObject acProv=ac==null?null:chatProviderOf(ac,false);
            sb.append("主模型：").append(ac==null?"未设置":chatModelName(ac,false))
              .append(acProv!=null&&js(acProv,"base","").trim().length()>0?"（已选提供商）":"（还没选对话模型）").append("\n");
            sb.append("备用模型：").append(ac!=null&&chatProviderOf(ac,true)!=null?chatModelName(ac,true):"未设置").append("\n");
        }});
        diagSection(sb,"消息统计",new Runnable(){public void run(){
            sb.append("今日消息：").append(todayMsg.get())
              .append(" · 今日 Token：").append(tokenTodayTotal()).append("\n");
        }});
        diagSection(sb,"插件与任务",new Runnable(){public void run(){
            int bad=0,installed=0;
            if(pluginManager!=null&&pluginManager.installed!=null){
                synchronized(pluginManager.installed){
                    installed=pluginManager.installed.size();
                    for(PluginManager.PluginInfo p:pluginManager.installed)
                        if(p!=null&&p.error!=null&&p.error.length()>0) bad++;
                }
            }
            sb.append("Python 插件：已安装 ").append(installed)
              .append(" 个，异常 ").append(bad).append(" 个\n");
            JSONArray t=tasks();
            sb.append("定时任务：").append(t==null?0:t.length()).append(" 个\n");
        }});
        diagSection(sb,"存储与唤醒锁",new Runnable(){public void run(){
            try{
                File dir=ctx==null?null:ctx.getFilesDir();
                if(dir!=null)
                    sb.append("本机存储可用：").append(fmtGB(dir.getUsableSpace())).append(" GB\n");
            }catch(Exception ignored){}
            sb.append("唤醒锁：").append(cfgB("wakeLock",true)?"开启":"关闭");
        }});
        return sb.toString();
    }
    void diagSection(StringBuilder sb,String name,Runnable r){
        try{ r.run(); }
        catch(Exception e){
            sb.append(name).append("：检查失败（中文提示：")
              .append(e.getClass().getSimpleName());
            if(e.getMessage()!=null&&e.getMessage().length()>0)
                sb.append("：").append(e.getMessage());
            sb.append("），其他项目继续检查\n");
        }
    }
    public List<JSONObject> sessionList(){
        List<JSONObject> out=new ArrayList<JSONObject>();
        try{
            JSONObject all=new JSONObject(cfg("sessionsJson","{}"));
            Iterator<String> it=all.keys();
            while(it.hasNext()){
                JSONObject o=all.optJSONObject(it.next());
                if(o!=null) out.add(o);
            }
        }catch(Exception ignored){}
        Collections.sort(out,new Comparator<JSONObject>(){
            public int compare(JSONObject a,JSONObject b){
                long ta=a.optLong("at",0),tb=b.optLong("at",0);
                return ta>tb?-1:(ta<tb?1:0);
            }});
        return out;
    }
    public void deleteSession(String key){
        try{
            JSONObject all=new JSONObject(cfg("sessionsJson","{}"));
            all.remove(key);
            setCfg("sessionsJson",all.toString());
            clearContext(key);
        }catch(Exception ignored){}
    }

    // ---------- 微信 ClawBot 入站 ----------
    void handleWeixinMessage(final BotRuntime rt,String senderId,String text,String contextToken,int kind){
        if(contextToken!=null && contextToken.length()>0)
            setCfg(ctxKeyFor(rt.bot,senderId),contextToken);
        bumpTodayMsg();
        if(kind==2||kind==4||kind==5){
            String label=kind==2?"图片":(kind==4?"文件":"视频");
            log("["+rt.name()+"] 微信收到"+label+"（暂不下载媒体，已回复占位提示）");
            addMsg("["+rt.name()+"] 微信ClawBot","["+label+"]","已收到，暂不能查看"+label);
            try{ rt.weixin.sendText(senderId,contextToken,
                "收到"+label+"啦。Sky Bot 还不能查看"+label+"，你打字跟我说吧。"); }
            catch(Exception e){ log("["+rt.name()+"] 微信回复失败："+e.getMessage()); }
            return;
        }
        if(text==null || text.trim().length()==0){
            log("["+rt.name()+"] 微信收到空文本/无转写语音，已忽略");
            return;
        }
        log("["+rt.name()+"] 微信收到"+(kind==3?"语音转写":"消息")+": "+cut(text,60));
        new Thread(new Runnable(){public void run(){
            rt.weixin.sendTyping(senderId,contextToken,1);
            String reply=dispatchBot(rt.id(),"wechat","private",senderId,0,text,true,"");
            rt.weixin.sendTyping(senderId,contextToken,2);
            if(reply!=null && reply.length()>0){
                try{
                    rt.weixin.sendText(senderId,contextToken,reply);
                    addMsg("["+rt.name()+"] 微信ClawBot",text,reply);
                    log("["+rt.name()+"] 微信回复 "+cut(reply,60));
                }catch(Exception e){ log("["+rt.name()+"] 微信回复失败："+e.getMessage()); }
            }
        }}).start();
    }

}
