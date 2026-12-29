package com.youran.skybot;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** 识图/生图/语音/重排：OpenAI 兼容接口。提供商来自 providersJson，
 *  配置文件里选的 id 优先，没选则用该类第一个填了地址和模型的。 */
public class AiMedia {
    static JSONObject provider(Core core, JSONObject config, String kind, String idKey){
        String want=config==null?"":Core.js(config,idKey,"").trim();
        JSONObject first=null;
        try{
            JSONArray a=new JSONArray(core.cfg("providersJson","[]"));
            for(int i=0;i<a.length();i++){
                JSONObject p=a.optJSONObject(i); if(p==null) continue;
                String k=Core.js(p,"kind","chat"); if(k.length()==0)k="chat";
                if(!kind.equals(k)) continue;
                if(want.length()>0 && want.equals(Core.js(p,"id",""))) return p;
                if(first==null && Core.js(p,"base","").trim().length()>0
                        && Core.js(p,"model","").trim().length()>0) first=p;
            }
        }catch(Exception ignored){}
        return want.length()>0?null:first;
    }
    static String base(JSONObject p){ return Core.normalizeBase(Core.js(p,"base","")); }
    static Map<String,String> auth(JSONObject p){
        Map<String,String> h=new HashMap<String,String>();
        String key=Core.js(p,"key","").trim();
        if(key.length()>0){ h.put("Authorization","Bearer "+key); h.put("x-api-key",key); }
        return h;
    }
    static String need(String kindName){
        return "还没配"+kindName+"模型。去「模型提供商」页对应标签新增一家填密钥和模型，"
            +"再到配置文件里选它，就能用了。";
    }
    public static boolean has(Core core,JSONObject config,String kind,String idKey){
        JSONObject p=provider(core,config,kind,idKey);
        return p!=null && Core.js(p,"base","").trim().length()>0
            && Core.js(p,"model","").trim().length()>0;
    }
    public static String vision(Core core,JSONObject config,byte[] img,String mime,String caption) throws Exception{
        JSONObject p=provider(core,config,"vision","visionProviderId");
        if(p==null||Core.js(p,"model","").trim().length()==0) return need("识图");
        String prompt=caption!=null&&caption.trim().length()>0?caption.trim()
            :"请描述这张图片的内容，图里有文字就把文字读出来。";
        JSONObject text=new JSONObject(); text.put("type","text"); text.put("text",prompt);
        JSONObject iu=new JSONObject(); iu.put("type","image_url");
        JSONObject u=new JSONObject();
        u.put("url","data:"+(mime==null?"image/jpeg":mime)+";base64,"
            +Base64.getEncoder().encodeToString(img));
        iu.put("image_url",u);
        JSONArray content=new JSONArray(); content.put(text); content.put(iu);
        JSONObject msg=new JSONObject(); msg.put("role","user"); msg.put("content",content);
        JSONArray msgs=new JSONArray(); msgs.put(msg);
        JSONObject body=new JSONObject();
        body.put("model",Core.js(p,"model","")); body.put("messages",msgs);
        body.put("max_tokens",1024);
        String resp=core.httpPostJson(base(p)+"/chat/completions",body.toString(),auth(p),90000);
        JSONObject root=new JSONObject(resp);
        String out=root.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content","").trim();
        return out.length()>0?out:"（识图模型没有返回内容）";
    }
    public static byte[] image(Core core,JSONObject config,String prompt) throws Exception{
        JSONObject p=provider(core,config,"image","imageProviderId");
        if(p==null||Core.js(p,"model","").trim().length()==0)
            throw new Exception(need("生图"));
        JSONObject body=new JSONObject();
        body.put("model",Core.js(p,"model","")); body.put("prompt",prompt);
        body.put("n",1); body.put("size","1024x1024");
        body.put("response_format","b64_json");
        String resp;
        try{ resp=core.httpPostJson(base(p)+"/images/generations",body.toString(),auth(p),180000); }
        catch(Exception e){
            // 有的兼容接口不认 response_format，去掉重试一次
            body.remove("response_format");
            resp=core.httpPostJson(base(p)+"/images/generations",body.toString(),auth(p),180000);
        }
        JSONObject root=new JSONObject(resp);
        JSONArray data=root.optJSONArray("data");
        if(data==null||data.length()==0) throw new Exception("生图接口没返回图片："+Core.cut(resp,160));
        JSONObject d=data.getJSONObject(0);
        String b64=d.optString("b64_json","");
        if(b64.length()>0) return Base64.getDecoder().decode(b64);
        String url=d.optString("url","");
        if(url.length()>0) return download(url,auth(p));
        throw new Exception("生图接口返回里没有图片数据");
    }
    public static String stt(Core core,JSONObject config,byte[] audio,String filename) throws Exception{
        JSONObject p=provider(core,config,"stt","sttProviderId");
        if(p==null||Core.js(p,"model","").trim().length()==0) return need("语音转文字");
        String boundary="skybot"+System.currentTimeMillis();
        HttpURLConnection c=(HttpURLConnection)new URL(base(p)+"/audio/transcriptions").openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(30000); c.setReadTimeout(120000);
        c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
        for(Map.Entry<String,String> e:auth(p).entrySet()) c.setRequestProperty(e.getKey(),e.getValue());
        OutputStream os=c.getOutputStream();
        writePart(os,boundary,"model",Core.js(p,"model",""));
        writePart(os,boundary,"response_format","json");
        os.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
            +(filename==null?"voice.ogg":filename)+"\"\r\nContent-Type: application/octet-stream\r\n\r\n")
            .getBytes("UTF-8"));
        os.write(audio); os.write("\r\n".getBytes("UTF-8"));
        os.write(("--"+boundary+"--\r\n").getBytes("UTF-8")); os.close();
        String resp=core.readResp(c);
        try{ return new JSONObject(resp).optString("text",resp).trim(); }
        catch(Exception e){ return resp.trim(); }
    }
    public static byte[] tts(Core core,JSONObject config,String text) throws Exception{
        JSONObject p=provider(core,config,"tts","ttsProviderId");
        if(p==null||Core.js(p,"model","").trim().length()==0)
            throw new Exception(need("文字转语音"));
        JSONObject body=new JSONObject();
        body.put("model",Core.js(p,"model","")); body.put("input",text);
        body.put("voice",core.cfg("ttsVoice","alloy"));
        body.put("response_format","mp3");
        HttpURLConnection c=(HttpURLConnection)new URL(base(p)+"/audio/speech").openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(30000); c.setReadTimeout(120000);
        c.setRequestProperty("Content-Type","application/json; charset=utf-8");
        for(Map.Entry<String,String> e:auth(p).entrySet()) c.setRequestProperty(e.getKey(),e.getValue());
        OutputStream os=c.getOutputStream(); os.write(body.toString().getBytes("UTF-8")); os.close();
        int code=c.getResponseCode();
        InputStream in=code>=400?c.getErrorStream():c.getInputStream();
        byte[] data=readAll(in);
        if(code>=400) throw new IOException("HTTP "+code+" "+Core.cut(new String(data,"UTF-8"),160));
        return data;
    }
    /** 重排：返回按相关性排序的下标；没配/失败返回 null，调用方降级原顺序。 */
    public static List<Integer> rerank(Core core,JSONObject config,String query,List<String> docs){
        try{
            JSONObject p=provider(core,config,"rerank","rerankProviderId");
            if(p==null||Core.js(p,"model","").trim().length()==0||docs.size()<2) return null;
            JSONObject body=new JSONObject();
            body.put("model",Core.js(p,"model","")); body.put("query",query);
            JSONArray arr=new JSONArray();
            for(String d:docs) arr.put(d.length()>2000?d.substring(0,2000):d);
            body.put("documents",arr); body.put("top_n",docs.size());
            String resp=core.httpPostJson(base(p)+"/rerank",body.toString(),auth(p),30000);
            JSONObject root=new JSONObject(resp);
            JSONArray results=root.optJSONArray("results");
            if(results==null) results=root.optJSONArray("data");
            if(results==null) return null;
            List<Integer> out=new ArrayList<Integer>();
            for(int i=0;i<results.length();i++){
                JSONObject r=results.optJSONObject(i); if(r==null) continue;
                int idx=r.optInt("index",-1);
                if(idx>=0&&idx<docs.size()&&!out.contains(idx)) out.add(idx);
            }
            return out.isEmpty()?null:out;
        }catch(Exception e){
            core.log("重排失败，降级原顺序："+e.getMessage());
            return null;
        }
    }
    static void writePart(OutputStream os,String boundary,String name,String value) throws Exception{
        os.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+name
            +"\"\r\n\r\n"+value+"\r\n").getBytes("UTF-8"));
    }
    public static byte[] download(String url,Map<String,String> headers) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(30000); c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent","Mozilla/5.0 SkyBot/0.2.1-test");
        if(headers!=null) for(Map.Entry<String,String> e:headers.entrySet())
            c.setRequestProperty(e.getKey(),e.getValue());
        int code=c.getResponseCode();
        if(code>=400) throw new IOException("下载失败 HTTP "+code);
        return readAll(c.getInputStream());
    }
    static byte[] readAll(InputStream in) throws Exception{
        ByteArrayOutputStream bos=new ByteArrayOutputStream();
        byte[] buf=new byte[8192]; int n;
        while((n=in.read(buf))!=-1){ bos.write(buf,0,n);
            if(bos.size()>30*1024*1024) throw new IOException("文件太大（超过30MB）"); }
        return bos.toByteArray();
    }
    public static String mimeOf(byte[] b,String fallback){
        if(b!=null&&b.length>4){
            if((b[0]&0xff)==0x89&&b[1]=='P') return "image/png";
            if((b[0]&0xff)==0xff&&(b[1]&0xff)==0xd8) return "image/jpeg";
            if(b[0]=='G'&&b[1]=='I') return "image/gif";
            if(b[0]=='R'&&b[1]=='I') return "image/webp";
        }
        return fallback==null?"image/jpeg":fallback;
    }
}
