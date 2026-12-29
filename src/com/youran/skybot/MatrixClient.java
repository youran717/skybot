package com.youran.skybot;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Matrix 客户端：homeserver + access token，长轮询 /sync，不用公网回调。
 *  token 只存本机，只发给填的 homeserver，不写日志。 */
public class MatrixClient {
    public interface Listener{
        void onState(boolean connected,String text);
        void onMessage(String roomId,String sender,String eventId,String text,
                       String kind,String mxcUrl);
        void log(String s);
    }
    private final Listener listener;
    private volatile boolean wantRun=false;
    private volatile String statusText="未连接";
    private String homeserver="", token="", userId="", since="";
    private volatile int generation=0;
    public MatrixClient(Listener l){ listener=l; }
    public String statusText(){ return statusText; }
    private void setState(boolean c,String t){ statusText=t; listener.onState(c,t); }
    public synchronized void start(String server,String accessToken){
        stopInternal();
        homeserver=server==null?"":server.trim();
        while(homeserver.endsWith("/")) homeserver=homeserver.substring(0,homeserver.length()-1);
        if(homeserver.length()>0&&!homeserver.startsWith("http")) homeserver="https://"+homeserver;
        token=accessToken==null?"":accessToken.trim();
        if(homeserver.length()==0||token.length()==0){
            setState(false,"未填写 homeserver 或 access token"); return;
        }
        wantRun=true; since=""; userId="";
        final int gen=++generation;
        setState(false,"正在连接 Matrix…");
        new Thread(new Runnable(){public void run(){ loop(gen); }},"matrix").start();
    }
    public synchronized void stop(){ stopInternal(); setState(false,"未连接"); }
    private void stopInternal(){ wantRun=false; generation++; }
    private Map<String,String> auth(){
        Map<String,String> h=new HashMap<String,String>();
        h.put("Authorization","Bearer "+token); return h;
    }
    private void loop(int gen){
        int backoff=3000; boolean first=true;
        while(wantRun&&gen==generation){
            try{
                if(userId.length()==0){
                    JSONObject who=new JSONObject(req("GET",
                        homeserver+"/_matrix/client/v3/account/whoami",null,15000));
                    userId=who.optString("user_id","");
                    if(userId.length()==0) throw new Exception("token 无效，拿不到账号");
                    listener.log("Matrix 账号已确认："+userId);
                    setState(true,"已连接（"+userId+"）");
                }
                String url=homeserver+"/_matrix/client/v3/sync?timeout=25000"
                    +(since.length()>0?"&since="+URLEncoder.encode(since,"UTF-8"):"");
                JSONObject root=new JSONObject(req("GET",url,null,40000));
                since=root.optString("next_batch",since);
                backoff=3000;
                if(first){ first=false; continue; } // 首轮只拿游标，不回旧消息
                JSONObject rooms=root.optJSONObject("rooms");
                if(rooms==null) continue;
                JSONObject invite=rooms.optJSONObject("invite");
                if(invite!=null){
                    Iterator<String> it=invite.keys();
                    while(it.hasNext()){
                        String room=it.next();
                        try{ req("POST",homeserver+"/_matrix/client/v3/join/"
                            +URLEncoder.encode(room,"UTF-8"),"{}",15000);
                            listener.log("Matrix 已自动加入被邀请的房间");
                        }catch(Exception ignored){}
                    }
                }
                JSONObject join=rooms.optJSONObject("join");
                if(join==null) continue;
                Iterator<String> it=join.keys();
                while(it.hasNext()){
                    String room=it.next();
                    JSONObject rd=join.optJSONObject(room); if(rd==null) continue;
                    JSONObject tl=rd.optJSONObject("timeline"); if(tl==null) continue;
                    JSONArray evs=tl.optJSONArray("events"); if(evs==null) continue;
                    for(int i=0;i<evs.length();i++){
                        JSONObject ev=evs.optJSONObject(i); if(ev==null) continue;
                        if(!"m.room.message".equals(ev.optString("type",""))) continue;
                        String sender=ev.optString("sender","");
                        if(sender.equals(userId)) continue;
                        JSONObject content=ev.optJSONObject("content");
                        if(content==null) continue;
                        String mt=content.optString("msgtype","");
                        String body=content.optString("body","").trim();
                        String mxc=content.optString("url","");
                        if("m.text".equals(mt)&&body.length()>0)
                            listener.onMessage(room,sender,ev.optString("event_id",""),body,"text","");
                        else if("m.image".equals(mt))
                            listener.onMessage(room,sender,ev.optString("event_id",""),body,"image",mxc);
                        else if("m.audio".equals(mt))
                            listener.onMessage(room,sender,ev.optString("event_id",""),body,"voice",mxc);
                    }
                }
            }catch(Exception e){
                if(!wantRun||gen!=generation) break;
                String msg=String.valueOf(e.getMessage());
                setState(false,"连接失败："+Core.cut(msg,100));
                listener.log("Matrix 连接失败（中文提示：检查 homeserver 地址和 "
                    +"access token）："+Core.cut(msg,140));
                try{ Thread.sleep(backoff); }catch(InterruptedException ignored){}
                backoff=Math.min(backoff*2,60000);
            }
        }
    }
    public byte[] download(String mxc) throws Exception{
        // mxc://server/mediaId
        String s=mxc.startsWith("mxc://")?mxc.substring(6):mxc;
        int slash=s.indexOf('/');
        if(slash<0) throw new Exception("媒体地址不对");
        String url=homeserver+"/_matrix/client/v1/media/download/"
            +URLEncoder.encode(s.substring(0,slash),"UTF-8")+"/"
            +URLEncoder.encode(s.substring(slash+1),"UTF-8");
        try{ return AiMedia.download(url,auth()); }
        catch(Exception e){
            return AiMedia.download(homeserver+"/_matrix/media/v3/download/"
                +URLEncoder.encode(s.substring(0,slash),"UTF-8")+"/"
                +URLEncoder.encode(s.substring(slash+1),"UTF-8"),auth());
        }
    }
    public boolean sendText(String roomId,String text){
        try{
            JSONObject body=new JSONObject();
            body.put("msgtype","m.text"); body.put("body",text);
            sendEvent(roomId,body); return true;
        }catch(Exception e){ listener.log("Matrix 回复失败："+Core.cut(String.valueOf(e.getMessage()),140)); return false; }
    }
    public boolean sendImage(String roomId,byte[] img,String caption){
        return sendMedia(roomId,img,"image/jpeg","m.image",
            caption==null||caption.length()==0?"image.jpg":caption);
    }
    public boolean sendVoice(String roomId,byte[] audio){
        return sendMedia(roomId,audio,"audio/mpeg","m.audio","voice.mp3");
    }
    private boolean sendMedia(String roomId,byte[] data,String mime,String msgtype,String name){
        try{
            HttpURLConnection c=(HttpURLConnection)new URL(homeserver
                +"/_matrix/media/v3/upload?filename="+URLEncoder.encode(name,"UTF-8"))
                .openConnection();
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setConnectTimeout(30000); c.setReadTimeout(60000);
            c.setRequestProperty("Authorization","Bearer "+token);
            c.setRequestProperty("Content-Type",mime);
            OutputStream os=c.getOutputStream(); os.write(data); os.close();
            JSONObject up=new JSONObject(TelegramClient.read(c));
            String mxc=up.optString("content_uri","");
            if(mxc.length()==0) throw new Exception("上传媒体没返回地址");
            JSONObject body=new JSONObject();
            body.put("msgtype",msgtype); body.put("body",name); body.put("url",mxc);
            JSONObject info=new JSONObject(); info.put("mimetype",mime); info.put("size",data.length);
            body.put("info",info);
            sendEvent(roomId,body); return true;
        }catch(Exception e){ listener.log("Matrix 发媒体失败："+Core.cut(String.valueOf(e.getMessage()),140)); return false; }
    }
    private void sendEvent(String roomId,JSONObject body) throws Exception{
        String txn="skybot"+System.currentTimeMillis()+new Random().nextInt(100000);
        req("PUT",homeserver+"/_matrix/client/v3/rooms/"
            +URLEncoder.encode(roomId,"UTF-8")+"/send/m.room.message/"+txn,
            body.toString(),20000);
    }
    private String req(String method,String url,String body,int timeout) throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(timeout); c.setReadTimeout(timeout);
        c.setRequestProperty("Authorization","Bearer "+token);
        if(body!=null){
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/json; charset=utf-8");
            OutputStream os=c.getOutputStream(); os.write(body.getBytes("UTF-8")); os.close();
        }
        return TelegramClient.read(c);
    }
}
