package com.youran.skybot;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** MCP 基础版：Streamable HTTP JSON-RPC。
 *  initialize -> notifications/initialized -> tools/list / tools/call。
 *  兼容普通 JSON 和 SSE（data: 行）两种响应，带 Mcp-Session-Id。 */
public class McpClient {
    private final Core core;
    private String sessionId="";
    private JSONArray cachedTools=null;
    private long cachedAt=0;
    public McpClient(Core c){ core=c; }
    public boolean configured(){ return core.cfg("mcpUrl","").trim().length()>0; }
    private JSONObject rpc(String method,JSONObject params,boolean notification) throws Exception{
        String url=core.cfg("mcpUrl","").trim();
        if(url.length()==0) throw new Exception("还没填 MCP 连接地址（插件页 MCP 标签）");
        JSONObject body=new JSONObject();
        body.put("jsonrpc","2.0"); body.put("method",method);
        if(!notification) body.put("id",System.currentTimeMillis()%1000000);
        if(params!=null) body.put("params",params);
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setDoOutput(true);
        c.setConnectTimeout(15000); c.setReadTimeout(60000);
        c.setRequestProperty("Content-Type","application/json; charset=utf-8");
        c.setRequestProperty("Accept","application/json, text/event-stream");
        String tok=core.cfg("mcpToken","").trim();
        if(tok.length()>0) c.setRequestProperty("Authorization","Bearer "+tok);
        if(sessionId.length()>0) c.setRequestProperty("Mcp-Session-Id",sessionId);
        OutputStream os=c.getOutputStream(); os.write(body.toString().getBytes("UTF-8")); os.close();
        String sid=c.getHeaderField("Mcp-Session-Id");
        if(sid!=null&&sid.length()>0) sessionId=sid;
        int code=c.getResponseCode();
        InputStream in=code>=400?c.getErrorStream():c.getInputStream();
        String resp="";
        if(in!=null){
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            byte[] buf=new byte[8192]; int n;
            while((n=in.read(buf))!=-1) bos.write(buf,0,n);
            resp=bos.toString("UTF-8");
        }
        if(notification&&(code==200||code==202||code==204)) return new JSONObject();
        if(code>=400) throw new Exception("MCP HTTP "+code+" "+Core.cut(resp,160));
        // SSE：取最后一条 data: 的 JSON
        String json=resp.trim();
        if(json.contains("data:")){
            String last="";
            for(String line:json.split("\n")){
                line=line.trim();
                if(line.startsWith("data:")) last=line.substring(5).trim();
            }
            json=last;
        }
        if(json.length()==0) return new JSONObject();
        JSONObject root=new JSONObject(json);
        if(root.has("error")&&!root.isNull("error"))
            throw new Exception("MCP 错误："+Core.cut(root.optJSONObject("error")==null
                ?root.optString("error"):root.optJSONObject("error").optString("message",root.optString("error")),200));
        return root;
    }
    private void init() throws Exception{
        JSONObject params=new JSONObject();
        params.put("protocolVersion","2025-03-26");
        params.put("capabilities",new JSONObject());
        JSONObject info=new JSONObject();
        info.put("name","SkyBOT"); info.put("version","0.2.1-test");
        params.put("clientInfo",info);
        rpc("initialize",params,false);
        try{ rpc("notifications/initialized",new JSONObject(),true); }
        catch(Exception ignored){}
    }
    public synchronized JSONArray tools(boolean force) throws Exception{
        if(!force&&cachedTools!=null&&System.currentTimeMillis()-cachedAt<5*60*1000)
            return cachedTools;
        init();
        JSONObject root=rpc("tools/list",new JSONObject(),false);
        JSONObject result=root.optJSONObject("result");
        JSONArray tools=result==null?null:result.optJSONArray("tools");
        cachedTools=tools==null?new JSONArray():tools;
        cachedAt=System.currentTimeMillis();
        return cachedTools;
    }
    public synchronized String callTool(String name,JSONObject args) throws Exception{
        init();
        JSONObject params=new JSONObject();
        params.put("name",name);
        params.put("arguments",args==null?new JSONObject():args);
        JSONObject root=rpc("tools/call",params,false);
        JSONObject result=root.optJSONObject("result");
        if(result==null) return Core.cut(root.toString(),2000);
        JSONArray content=result.optJSONArray("content");
        StringBuilder sb=new StringBuilder();
        if(content!=null) for(int i=0;i<content.length();i++){
            JSONObject item=content.optJSONObject(i); if(item==null) continue;
            if("text".equals(item.optString("type","")))
                sb.append(item.optString("text","")).append("\n");
            else sb.append("[").append(item.optString("type","内容")).append("]\n");
        }
        if(sb.length()==0&&result.has("structuredContent"))
            sb.append(result.opt("structuredContent").toString());
        String out=sb.toString().trim();
        if(result.optBoolean("isError",false)) out="工具报错："+out;
        return out.length()>4000?out.substring(0,4000):out;
    }
    /** 转成 OpenAI tools 格式给对话模型。 */
    public JSONArray openAiTools() throws Exception{
        JSONArray src=tools(false), out=new JSONArray();
        for(int i=0;i<src.length();i++){
            JSONObject t=src.optJSONObject(i); if(t==null) continue;
            JSONObject fn=new JSONObject();
            fn.put("name",t.optString("name",""));
            fn.put("description",t.optString("description",""));
            JSONObject schema=t.optJSONObject("inputSchema");
            fn.put("parameters",schema==null?new JSONObject("{\"type\":\"object\",\"properties\":{}}"):schema);
            JSONObject item=new JSONObject();
            item.put("type","function"); item.put("function",fn);
            out.put(item);
        }
        return out;
    }
}
