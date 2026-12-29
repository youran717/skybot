package com.youran.skybot;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Telegram 官方 Bot：Bot Token 长轮询 getUpdates，不用公网回调。
 *  Token 只存本机，只发给 api.telegram.org，不写日志。 */
public class TelegramClient {
    public interface Listener{
        void onState(boolean connected,String text);
        /** kind: text/image/voice；fileId 媒体时非空 */
        void onMessage(boolean group,String chatId,String userId,String msgId,
                       String text,boolean mentioned,String kind,String fileId);
        void log(String s);
    }
    private final Listener listener;
    private volatile boolean wantRun=false;
    private volatile String statusText="未连接";
    private String token="", username="";
    private long offset=0;
    private volatile int generation=0;
    public TelegramClient(Listener l){ listener=l; }
    public String statusText(){ return statusText; }
    private void setState(boolean c,String t){ statusText=t; listener.onState(c,t); }
    public synchronized void start(String botToken){
        stopInternal();
        token=botToken==null?"":botToken.trim();
        if(token.length()==0){ setState(false,"未填写 Bot Token"); return; }
        wantRun=true;
        final int gen=++generation;
        setState(false,"正在连接 Telegram…");
        new Thread(new Runnable(){public void run(){ loop(gen); }},"telegram").start();
    }
    public synchronized void stop(){ stopInternal(); setState(false,"未连接"); }
    private void stopInternal(){ wantRun=false; generation++; }
    private String api(String method){ return "https://api.telegram.org/bot"+token+"/"+method; }
    private void loop(int gen){
        int backoff=3000;
        while(wantRun&&gen==generation){
            try{
                if(username.length()==0){
                    JSONObject me=new JSONObject(httpGet(api("getMe"),15000))
                        .optJSONObject("result");
                    if(me==null) throw new Exception("Token 无效，拿不到 Bot 身份");
                    username=me.optString("username","");
                    listener.log("Telegram Bot 身份已确认：@"+username);
                    setState(true,"已连接（@"+username+"）");
                }
                String url=api("getUpdates")+"?timeout=25&offset="+offset
                    +"&allowed_updates=%5B%22message%22%5D";
                JSONObject root=new JSONObject(httpGet(url,40000));
                JSONArray arr=root.optJSONArray("result");
                backoff=3000;
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject up=arr.optJSONObject(i); if(up==null) continue;
                    offset=Math.max(offset,up.optLong("update_id",0)+1);
                    JSONObject m=up.optJSONObject("message");
                    if(m!=null) handle(m);
                }
            }catch(Exception e){
                if(!wantRun||gen!=generation) break;
                String msg=String.valueOf(e.getMessage());
                setState(false,"连接失败："+Core.cut(msg,100));
                listener.log("Telegram 连接失败（中文提示：检查 Token、网络能否连 "
                    +"api.telegram.org，国内网络可能需要代理）："+Core.cut(msg,140));
                try{ Thread.sleep(backoff); }catch(InterruptedException ignored){}
                backoff=Math.min(backoff*2,60000);
            }
        }
    }
    private void handle(JSONObject m){
        JSONObject from=m.optJSONObject("from");
        if(from!=null&&from.optBoolean("is_bot",false)) return;
        JSONObject chat=m.optJSONObject("chat"); if(chat==null) return;
        String chatId=String.valueOf(chat.optLong("id",0));
        String type=chat.optString("type","private");
        boolean group=!"private".equals(type);
        String userId=from==null?"":String.valueOf(from.optLong("id",0));
        String msgId=String.valueOf(m.optLong("message_id",0));
        String text=m.optString("text","").trim();
        String caption=m.optString("caption","").trim();
        boolean mentioned=!group||(username.length()>0
            &&(text.contains("@"+username)||caption.contains("@"+username)));
        text=text.replace("@"+username,"").trim();
        caption=caption.replace("@"+username,"").trim();
        JSONArray photo=m.optJSONArray("photo");
        if(photo!=null&&photo.length()>0){
            JSONObject best=photo.optJSONObject(photo.length()-1);
            listener.onMessage(group,chatId,userId,msgId,caption,mentioned,
                "image",best==null?"":best.optString("file_id",""));
            return;
        }
        JSONObject voice=m.optJSONObject("voice");
        if(voice==null) voice=m.optJSONObject("audio");
        if(voice!=null){
            listener.onMessage(group,chatId,userId,msgId,caption,mentioned,
                "voice",voice.optString("file_id",""));
            return;
        }
        JSONObject doc=m.optJSONObject("document");
        if(doc!=null&&doc.optString("mime_type","").startsWith("image/")){
            listener.onMessage(group,chatId,userId,msgId,caption,mentioned,
                "image",doc.optString("file_id",""));
            return;
        }
        if(text.length()>0)
            listener.onMessage(group,chatId,userId,msgId,text,mentioned,"text","");
    }
    public byte[] download(String fileId) throws Exception{
        JSONObject r=new JSONObject(httpGet(api("getFile")+"?file_id="
            +URLEncoder.encode(fileId,"UTF-8"),15000)).optJSONObject("result");
        String path=r==null?"":r.optString("file_path","");
        if(path.length()==0) throw new Exception("拿不到文件下载地址");
        return AiMedia.download("https://api.telegram.org/file/bot"+token+"/"+path,null);
    }
    public boolean sendText(String chatId,String text){
        try{
            String rest=text;
            while(rest.length()>0){
                String chunk=rest.length()>3900?rest.substring(0,3900):rest;
                rest=rest.length()>3900?rest.substring(3900):"";
                JSONObject body=new JSONObject();
                body.put("chat_id",chatId); body.put("text",chunk);
                httpPost(api("sendMessage"),body.toString(),20000);
            }
            return true;
        }catch(Exception e){ listener.log("Telegram 回复失败："+Core.cut(String.valueOf(e.getMessage()),140)); return false; }
    }
    public boolean sendPhoto(String chatId,byte[] img,String caption){
        return sendFile("sendPhoto","photo","image.jpg",img,chatId,caption);
    }
    public boolean sendVoice(String chatId,byte[] audio){
        return sendFile("sendVoice","voice","voice.mp3",audio,chatId,"");
    }
    private boolean sendFile(String method,String field,String filename,byte[] data,
                             String chatId,String caption){
        try{
            String boundary="skybot"+System.currentTimeMillis();
            HttpURLConnection c=(HttpURLConnection)new URL(api(method)).openConnection();
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setConnectTimeout(30000); c.setReadTimeout(60000);
            c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
            OutputStream os=c.getOutputStream();
            AiMedia.writePart(os,boundary,"chat_id",chatId);
            if(caption!=null&&caption.length()>0)
                AiMedia.writePart(os,boundary,"caption",caption.length()>1000?caption.substring(0,1000):caption);
            os.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+field
                +"\"; filename=\""+filename+"\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                .getBytes("UTF-8"));
            os.write(data); os.write("\r\n".getBytes("UTF-8"));
            os.write(("--"+boundary+"--\r\n").getBytes("UTF-8")); os.close();
            int code=c.getResponseCode();
            if(code>=400) throw new IOException("HTTP "+code);
            return true;
        }catch(Exception e){ listener.log("Telegram 发"+field+"失败："+Core.cut(String.valueOf(e.getMessage()),140)); return false; }
    }
    static String httpGet(String url,int timeout) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        return read(c);
    }
    static String httpPost(String url,String body,int timeout) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("Content-Type","application/json; charset=utf-8");
        OutputStream os=c.getOutputStream(); os.write(body.getBytes("UTF-8")); os.close();
        return read(c);
    }
    static String read(HttpURLConnection c) throws Exception{
        int code=c.getResponseCode();
        InputStream in=code>=400?c.getErrorStream():c.getInputStream();
        if(in==null) throw new IOException("HTTP "+code);
        ByteArrayOutputStream bos=new ByteArrayOutputStream();
        byte[] buf=new byte[8192]; int n;
        while((n=in.read(buf))!=-1) bos.write(buf,0,n);
        String s=bos.toString("UTF-8");
        if(code>=400) throw new IOException("HTTP "+code+" "+Core.cut(s,160));
        return s;
    }
}
