# -*- coding: utf-8 -*-
"""AstrBot 插件包识别：metadata.yaml / _conf_schema.json / pages 面板。

纯标准库：自带一个够用的 YAML 子集解析器（metadata.yaml 常见写法），
不引 PyYAML。复杂 YAML（锚点、标签等）解析不了时返回空 dict，
插件仍可按目录名加载，只是元数据少一点。
"""
import copy
import json
import os
import re

# ---------------- YAML 子集解析 ----------------

def _split_top(text, sep=","):
    parts, depth, quote, cur = [], 0, "", ""
    for ch in text:
        if quote:
            cur += ch
            if ch == quote:
                quote = ""
            continue
        if ch in "\"'":
            quote = ch
            cur += ch
        elif ch in "[{":
            depth += 1
            cur += ch
        elif ch in "]}":
            depth -= 1
            cur += ch
        elif ch == sep and depth == 0:
            parts.append(cur)
            cur = ""
        else:
            cur += ch
    if cur.strip():
        parts.append(cur)
    return parts


def _scalar(text):
    t = text.strip()
    if t == "" or t in ("~", "null", "Null", "NULL"):
        return None
    if t in ("true", "True", "TRUE"):
        return True
    if t in ("false", "False", "FALSE"):
        return False
    if len(t) >= 2 and t[0] == t[-1] and t[0] in "\"'":
        body = t[1:-1]
        if t[0] == '"':
            try:
                return json.loads(t)
            except Exception:
                return body
        return body.replace("''", "'")
    if t.startswith("[") and t.endswith("]"):
        inner = t[1:-1].strip()
        return [_scalar(p) for p in _split_top(inner)] if inner else []
    if t.startswith("{") and t.endswith("}"):
        inner = t[1:-1].strip()
        out = {}
        for p in _split_top(inner):
            if ":" in p:
                k, v = p.split(":", 1)
                out[str(_scalar(k))] = _scalar(v)
        return out
    try:
        return int(t)
    except ValueError:
        pass
    try:
        return float(t)
    except ValueError:
        pass
    return t


def _strip_comment(line):
    quote = ""
    for i, ch in enumerate(line):
        if quote:
            if ch == quote:
                quote = ""
        elif ch in "\"'":
            quote = ch
        elif ch == "#" and (i == 0 or line[i - 1] in " \t"):
            return line[:i].rstrip()
    return line.rstrip()


class _YamlParser:
    def __init__(self, text):
        self.lines = []  # (indent, content)
        for raw in text.replace("\t", "  ").splitlines():
            line = _strip_comment(raw)
            if not line.strip() or line.strip() in ("---", "..."):
                continue
            indent = len(line) - len(line.lstrip(" "))
            self.lines.append((indent, line.strip()))
        self.i = 0

    def parse(self):
        if not self.lines:
            return {}
        val = self._block(self.lines[0][0])
        return val if isinstance(val, dict) else {}

    def _block(self, indent):
        if self.i >= len(self.lines):
            return None
        ind, content = self.lines[self.i]
        if ind < indent:
            return None
        if content.startswith("- ") or content == "-":
            return self._list(indent)
        if self._is_kv(content):
            return self._dict(indent)
        self.i += 1
        return _scalar(content)

    @staticmethod
    def _is_kv(content):
        m = re.match(r"^[^:\[\]{},]+:(\s|$)", content)
        return bool(m)

    def _dict(self, indent):
        out = {}
        while self.i < len(self.lines):
            ind, content = self.lines[self.i]
            if ind != indent or content.startswith("- ") or not self._is_kv(content):
                break
            key, _, rest = content.partition(":")
            key = str(_scalar(key.strip()))
            rest = rest.strip()
            self.i += 1
            if rest in ("|", ">", "|-", ">-", "|+", ">+"):
                chunks = []
                while self.i < len(self.lines) and self.lines[self.i][0] > indent:
                    chunks.append(self.lines[self.i][1])
                    self.i += 1
                out[key] = (" " if rest.startswith(">") else "\n").join(chunks)
            elif rest:
                out[key] = _scalar(rest)
            elif self.i < len(self.lines) and self.lines[self.i][0] > indent:
                out[key] = self._block(self.lines[self.i][0])
            elif self.i < len(self.lines) and self.lines[self.i][0] == indent \
                    and self.lines[self.i][1].startswith("- "):
                out[key] = self._list(indent)
            else:
                out[key] = None
        return out

    def _list(self, indent):
        out = []
        while self.i < len(self.lines):
            ind, content = self.lines[self.i]
            if ind != indent or not (content.startswith("- ") or content == "-"):
                break
            item = content[1:].strip()
            self.i += 1
            if not item:
                if self.i < len(self.lines) and self.lines[self.i][0] > indent:
                    out.append(self._block(self.lines[self.i][0]))
                else:
                    out.append(None)
            elif self._is_kv(item):
                # "- key: value" 起头的 dict，后续行缩进对齐 key
                key, _, rest = item.partition(":")
                entry = {}
                rest = rest.strip()
                if rest:
                    entry[str(_scalar(key.strip()))] = _scalar(rest)
                elif self.i < len(self.lines) and self.lines[self.i][0] > indent + 2:
                    entry[str(_scalar(key.strip()))] = self._block(self.lines[self.i][0])
                else:
                    entry[str(_scalar(key.strip()))] = None
                if self.i < len(self.lines) and self.lines[self.i][0] > indent:
                    more = self._dict(self.lines[self.i][0])
                    if isinstance(more, dict):
                        entry.update(more)
                out.append(entry)
            else:
                out.append(_scalar(item))
        return out


def parse_yaml(text):
    try:
        return _YamlParser(text).parse()
    except Exception:
        return {}


# ---------------- 插件识别 ----------------

def sanitize_plugin_id(raw, fallback="plugin"):
    pid = re.sub(r"[^a-z0-9_\-]+", "-", str(raw or "").strip().lower())
    pid = re.sub(r"-{2,}", "-", pid).strip("-_")
    if not pid:
        pid = sanitize_plugin_id(fallback, "plugin")
    return pid


def parse_requirements(text):
    reqs = []
    for line in (text or "").splitlines():
        line = line.split(" #", 1)[0].strip()
        if not line or line.startswith("#") or line.startswith("-"):
            continue
        reqs.append(line)
    return reqs


def _page_name_from_declared(entry):
    if isinstance(entry, dict):
        raw = entry.get("name") or entry.get("path") or entry.get("route") \
            or entry.get("id") or ""
        title = entry.get("title") or entry.get("display_name") or ""
    else:
        raw, title = str(entry or ""), ""
    raw = raw.strip().strip("/")
    if raw.startswith("pages/"):
        raw = raw[len("pages/"):]
    if raw.endswith("/index.html"):
        raw = raw[:-len("/index.html")]
    elif raw.endswith(".html"):
        raw = raw.rsplit("/", 1)[0] if "/" in raw else ""
    name = raw.split("/")[0] if raw else ""
    if not re.fullmatch(r"[\w\-]+", name or ""):
        return None
    return {"name": name, "title": str(title or name)}


def discover_pages(plugin_dir, metadata=None):
    """pages/<page>/index.html 或 metadata 的 views/pages 声明才有面板。"""
    pages, seen = [], set()
    pages_dir = os.path.join(plugin_dir, "pages")
    if os.path.isdir(pages_dir):
        for name in sorted(os.listdir(pages_dir)):
            if re.fullmatch(r"[\w\-]+", name) and os.path.isfile(
                    os.path.join(pages_dir, name, "index.html")):
                pages.append({"name": name, "title": name})
                seen.add(name)
    declared = []
    meta = metadata or {}
    for key in ("views", "pages"):
        val = meta.get(key)
        if isinstance(val, list):
            declared.extend(val)
        elif isinstance(val, dict):
            inner = val.get("pages") or val.get("views")
            if isinstance(inner, list):
                declared.extend(inner)
            elif val:
                declared.append(val)
        elif isinstance(val, str) and val:
            declared.append(val)
    for entry in declared:
        page = _page_name_from_declared(entry)
        if page and page["name"] not in seen:
            pages.append(page)
            seen.add(page["name"])
        elif page:
            for p in pages:
                if p["name"] == page["name"] and page["title"] != page["name"]:
                    p["title"] = page["title"]
    return pages


def load_conf_schema(plugin_dir):
    path = os.path.join(plugin_dir, "_conf_schema.json")
    if not os.path.isfile(path):
        return {}
    try:
        with open(path, encoding="utf-8-sig") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def scan_plugin_dir(plugin_dir, dirname):
    """识别一个插件目录；不是插件返回 None。"""
    meta, fmt, metadata = None, None, {}
    pj = os.path.join(plugin_dir, "plugin.json")
    my = None
    for cand in ("metadata.yaml", "metadata.yml"):
        if os.path.isfile(os.path.join(plugin_dir, cand)):
            my = os.path.join(plugin_dir, cand)
            break
    if os.path.isfile(pj):
        try:
            with open(pj, encoding="utf-8-sig") as f:
                meta = json.load(f)
        except Exception:
            return None
        fmt = "skybot"
        if my:
            try:
                with open(my, encoding="utf-8-sig") as f:
                    metadata = parse_yaml(f.read())
            except Exception:
                metadata = {}
    elif my and os.path.isfile(os.path.join(plugin_dir, "main.py")):
        try:
            with open(my, encoding="utf-8-sig") as f:
                metadata = parse_yaml(f.read())
        except Exception:
            metadata = {}
        fmt = "astrbot"
        meta = {
            "id": sanitize_plugin_id(metadata.get("name") or dirname, dirname),
            "name": metadata.get("display_name") or metadata.get("name") or dirname,
            "version": str(metadata.get("version") or ""),
            "author": metadata.get("author") or "",
            "description": metadata.get("desc") or metadata.get("description") or "",
            "repo": metadata.get("repo") or "",
            "entry": "main.py",
            "permissions": ["message.receive", "message.reply", "log", "config", "ai"],
        }
    else:
        return None
    meta = dict(meta)
    meta["id"] = sanitize_plugin_id(meta.get("id") or dirname, dirname) \
        if fmt == "astrbot" else (meta.get("id") or dirname)
    meta.setdefault("entry", "main.py")
    meta["_dir"] = plugin_dir
    meta["format"] = fmt
    meta["metadata"] = metadata
    meta["display_name"] = metadata.get("display_name") or meta.get("name") or meta["id"]
    meta["repo"] = meta.get("repo") or metadata.get("repo") or ""
    meta["pages"] = discover_pages(plugin_dir, metadata)
    meta["conf_schema"] = load_conf_schema(plugin_dir)
    req_path = os.path.join(plugin_dir, "requirements.txt")
    reqs = []
    if os.path.isfile(req_path):
        try:
            with open(req_path, encoding="utf-8-sig", errors="replace") as f:
                reqs = parse_requirements(f.read())
        except Exception:
            reqs = []
    meta["requirements"] = reqs
    if fmt == "astrbot" and not meta.get("dependencies"):
        meta["dependencies"] = reqs
    return meta


def find_zip_plugin_root(names):
    """zip 里找插件根：根目录或一层目录含 plugin.json / metadata.yaml+main.py。"""
    name_set = set(names)
    prefixes = [""]
    for n in names:
        if "/" in n:
            top = n.split("/", 1)[0] + "/"
            if top not in prefixes:
                prefixes.append(top)
    # 根目录优先，其余按出现顺序；只认一层
    for prefix in prefixes:
        if prefix and prefix.count("/") != 1:
            continue
        if prefix + "plugin.json" in name_set:
            return prefix, "skybot"
        if (prefix + "metadata.yaml" in name_set
                or prefix + "metadata.yml" in name_set) \
                and prefix + "main.py" in name_set:
            return prefix, "astrbot"
    return None, None


# ---------------- _conf_schema ----------------

_ZERO = {"string": "", "text": "", "file": "", "int": 0, "float": 0.0,
         "bool": False, "list": [], "dict": {}, "object": {},
         "template_list": []}


def schema_defaults(schema):
    out = {}
    for key, spec in (schema or {}).items():
        if not isinstance(spec, dict):
            out[key] = copy.deepcopy(spec)
            continue
        typ = spec.get("type", "string")
        if typ == "object" and isinstance(spec.get("items"), dict):
            base = schema_defaults(spec["items"])
            if isinstance(spec.get("default"), dict):
                base.update(copy.deepcopy(spec["default"]))
            out[key] = base
        elif "default" in spec:
            out[key] = copy.deepcopy(spec["default"])
        else:
            out[key] = copy.deepcopy(_ZERO.get(typ, ""))
    return out


def _coerce(key, spec, value):
    typ = spec.get("type", "string") if isinstance(spec, dict) else "string"
    label = (spec.get("description") if isinstance(spec, dict) else None) or key
    try:
        if typ in ("string", "text", "file"):
            if isinstance(value, (dict, list)):
                raise ValueError
            value = "" if value is None else str(value)
        elif typ == "int":
            if isinstance(value, bool):
                raise ValueError
            value = int(float(value)) if isinstance(value, str) and "." in value \
                else int(value)
        elif typ == "float":
            if isinstance(value, bool):
                raise ValueError
            value = float(value)
        elif typ == "bool":
            if isinstance(value, str):
                value = value.strip().lower() in ("true", "1", "yes", "on")
            else:
                value = bool(value)
        elif typ in ("list", "template_list"):
            if not isinstance(value, list):
                raise ValueError
            value = copy.deepcopy(value)
        elif typ in ("dict", "object"):
            if not isinstance(value, dict):
                raise ValueError
            if typ == "object" and isinstance(spec.get("items"), dict):
                value = coerce_config(spec["items"], value, {})
            else:
                value = copy.deepcopy(value)
    except (ValueError, TypeError):
        raise IOError("配置「%s」格式不对（应为 %s 类型）" % (label, typ))
    options = spec.get("options") if isinstance(spec, dict) else None
    if options and all(not isinstance(o, (dict, list)) for o in options) \
            and value not in options:
        raise IOError("配置「%s」只能选：%s"
                      % (label, "、".join(str(o) for o in options)))
    return value


def coerce_config(schema, incoming, current):
    """按 schema 校验/转换 incoming，合并到 current（缺的保留现值/默认）。"""
    if not isinstance(incoming, dict):
        raise IOError("插件配置必须是对象")
    out = copy.deepcopy(current or {})
    for key, spec in (schema or {}).items():
        if key in incoming:
            out[key] = _coerce(key, spec, incoming[key])
    for key, value in incoming.items():
        if key not in (schema or {}):
            out[key] = copy.deepcopy(value)
    return out


# ---------------- pages 面板静态托管 ----------------

CONTENT_TYPES = {
    ".html": "text/html; charset=utf-8", ".htm": "text/html; charset=utf-8",
    ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8",
    ".json": "application/json; charset=utf-8", ".png": "image/png",
    ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".gif": "image/gif",
    ".svg": "image/svg+xml", ".webp": "image/webp", ".ico": "image/x-icon",
    ".txt": "text/plain; charset=utf-8", ".woff2": "font/woff2",
}


def resolve_page_file(plugin_dir, rel_path):
    """把面板相对路径解析到插件 pages/ 内；穿越/不存在返回 None。"""
    pages_root = os.path.realpath(os.path.join(plugin_dir, "pages"))
    rel = (rel_path or "").replace("\\", "/").lstrip("/")
    if not rel or rel.endswith("/"):
        rel += "index.html"
    candidate = os.path.realpath(os.path.join(pages_root, rel))
    if os.path.commonpath([candidate, pages_root]) != pages_root:
        return None
    if os.path.isdir(candidate):
        candidate = os.path.join(candidate, "index.html")
    if not os.path.isfile(candidate):
        return None
    return candidate


def bridge_script(plugin_id, page_name):
    pid = json.dumps(str(plugin_id))
    page = json.dumps(str(page_name or ""))
    return """<script>
(function(){
  var pid=%s, page=%s;
  var context={pluginName:pid,displayName:pid,pageName:page,pageTitle:page,
    locale:'zh-CN',i18n:{},isDark:false,themeColors:{},
    target:'plugin_page',sessionId:null};
  var listeners=[];
  function headers(extra){var h={'X-Skybot':'1'};if(extra)for(var k in extra)h[k]=extra[k];return h;}
  async function rawFetch(path,opts){
    opts=opts||{};var url=path;
    if(!/^https?:\/\//.test(url)&&url.charAt(0)!=='/')url='/api/'+url;
    opts.headers=headers(opts.headers);
    if(opts.body&&typeof opts.body!=='string'&&!(opts.body instanceof FormData)){opts.headers['Content-Type']='application/json';opts.body=JSON.stringify(opts.body);}
    return fetch(url,opts);
  }
  function unwrap(data){
    if(data&&typeof data==='object'&&data.status==='error')
      throw new Error(data.message||'请求失败');
    if(data&&typeof data==='object'&&'data' in data&&data.data!==null)
      return data.data;
    return data;
  }
  async function api(path,opts){
    var r=await rawFetch(path,opts);
    var ct=r.headers.get('content-type')||'';
    var data=ct.indexOf('json')>=0?await r.json().catch(function(){return{};}):await r.text();
    if(!r.ok)throw new Error((data&&data.error)||(data&&data.message)||('请求失败 HTTP '+r.status));
    return data;
  }
  function ep(endpoint,params){
    var e=String(endpoint||'').replace(/^\/+/,'');
    var url='/api/plugins/web/'+encodeURIComponent(pid)+'/'+e;
    if(params){var q=new URLSearchParams();
      for(var k in params)if(params[k]!==undefined)q.set(k,params[k]);
      var s=q.toString();if(s)url+='?'+s;}
    return url;
  }
  var sseSeq=0,sseMap={};
  var bridge={
    pluginId:pid, page:page,
    ready:async function(){
      try{var d=await api('/api/plugins/config?id='+encodeURIComponent(pid));
        if(d&&d.name)context.displayName=d.name;}catch(e){}
      listeners.forEach(function(f){try{f(context);}catch(e){}});
      return context;},
    getContext:function(){return context;},
    getLocale:function(){return context.locale;},
    getI18n:function(){return context.i18n;},
    t:function(key,fallback){return fallback||'';},
    onContext:function(handler){listeners.push(handler);
      try{handler(context);}catch(e){}
      return function(){listeners=listeners.filter(function(f){return f!==handler;});};},
    view:{subscribe:function(){throw new Error('UNSUPPORTED_CAPABILITY');},
          action:async function(){throw new Error('UNSUPPORTED_CAPABILITY');}},
    chat:{fill:async function(){throw new Error('UNSUPPORTED_CAPABILITY');},
          send:async function(){throw new Error('UNSUPPORTED_CAPABILITY');}},
    apiGet:async function(endpoint,params){return unwrap(await api(ep(endpoint,params)));},
    apiPost:async function(endpoint,body){return unwrap(await api(ep(endpoint),{method:'POST',body:body||{}}));},
    upload:async function(endpoint,file){
      var buf=await file.arrayBuffer();var bytes=new Uint8Array(buf);var bin='';
      for(var i=0;i<bytes.length;i+=8192)bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+8192));
      return unwrap(await api(ep(endpoint),{method:'POST',body:{__upload__:btoa(bin),
        filename:file.name||'',contentType:file.type||''}}));},
    download:async function(endpoint,params,filename){
      var r=await rawFetch(ep(endpoint,params));
      if(!r.ok)throw new Error('下载失败 HTTP '+r.status);
      var blob=await r.blob();var name=filename||'download';
      var a=document.createElement('a');a.href=URL.createObjectURL(blob);
      a.download=name;a.click();setTimeout(function(){URL.revokeObjectURL(a.href);},2000);
      return {filename:name};},
    subscribeSSE:async function(endpoint,handlers,params){
      handlers=handlers||{};var id='sse'+(++sseSeq);
      var ctrl=new AbortController();sseMap[id]=ctrl;
      (async function(){
        try{
          var r=await rawFetch(ep(endpoint,params),{signal:ctrl.signal});
          if(!r.ok)throw new Error('SSE HTTP '+r.status);
          if(handlers.onOpen)handlers.onOpen();
          var reader=r.body.getReader();var dec=new TextDecoder();var buf='';
          while(true){var chunk=await reader.read();if(chunk.done)break;
            buf+=dec.decode(chunk.value,{stream:true});
            var parts=buf.split('

');buf=parts.pop();
            parts.forEach(function(block){
              var raw='',eventType='message',lastId='';
              block.split('
').forEach(function(line){
                if(line.indexOf('data:')===0)raw+=line.slice(5).trim();
                else if(line.indexOf('event:')===0)eventType=line.slice(6).trim();
                else if(line.indexOf('id:')===0)lastId=line.slice(3).trim();});
              var parsed=raw;try{parsed=JSON.parse(raw);}catch(e){}
              if(handlers.onMessage)handlers.onMessage({raw:raw,parsed:parsed,eventType:eventType,lastEventId:lastId});});}
          if(handlers.onClose)handlers.onClose();
        }catch(e){if(!ctrl.signal.aborted&&handlers.onError)handlers.onError(e);}
      })();
      return id;},
    unsubscribeSSE:async function(id){
      if(sseMap[id]){sseMap[id].abort();delete sseMap[id];}
      return {ok:true};},
    getConfig:async function(){var d=await api('/api/plugins/config?id='+encodeURIComponent(pid));return d.config||{};},
    setConfig:async function(cfg){var d=await api('/api/plugins/config',{method:'POST',body:{id:pid,config:cfg||{}}});return d.config||{};},
    getPluginInfo:async function(){return api('/api/plugins/config?id='+encodeURIComponent(pid));},
    api:api, fetch:rawFetch
  };
  window.SkyBotPluginPage=bridge;
  window.AstrBotPluginPage=bridge;
  window.AstrBotPluginView=bridge;
  window.skybot=bridge;
  window.AstrBotBridge=bridge;
})();
</script>""" % (pid, page)


def inject_bridge(html, plugin_id, page_name):
    """bridge 必须注入到 <head> 最前面：插件页常在 head 里就有脚本，
    一加载就调 window.AstrBotPluginPage.ready()，注入到 </head> 前
    已经晚了（Linux 网页版 ready 未定义就是这个原因）。"""
    script = bridge_script(plugin_id, page_name)
    low = html.lower()
    idx = low.find("<head")
    if idx >= 0:
        end = html.find(">", idx)
        if end >= 0:
            return html[:end + 1] + script + html[end + 1:]
    idx = low.find("<html")
    if idx >= 0:
        end = html.find(">", idx)
        if end >= 0:
            return html[:end + 1] + "<head>" + script + "</head>" + html[end + 1:]
    idx = low.find("<body")
    if idx >= 0:
        end = html.find(">", idx)
        if end >= 0:
            return html[:end + 1] + script + html[end + 1:]
    # 没有 html/head/body：跳过 doctype 再注入，避免触发怪异模式
    m = re.match(r"\s*<!doctype[^>]*>", html, re.I)
    if m:
        return html[:m.end()] + script + html[m.end():]
    return script + html
