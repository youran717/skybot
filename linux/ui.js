/* SkyBOT Linux / Termux 版控制台 */
let S=null;              // /api/state
let provTab='chat', plugTab='installed';
let curProfile=null, curPersona=null, kbUploadTarget=null, qrTimer=null;
const TITLES={overview:['总览','一眼看清机器人现在跑得怎么样'],bots:['机器人','微信 / QQ / Discord / Telegram / Matrix 全部在这里管'],
 providers:['模型提供商','Key 只填在这里，配置文件里只选模型'],plugins:['插件','Python 插件，装好启用即可'],
 profiles:['配置文件','一套配置 = 模型 + 人格 + 唤醒规则'],persona:['人格设定','决定机器人说话的样子'],
 kb:['知识库','把文档喂给机器人，回答时先查这里'],tasks:['未来任务','到点自动发消息或让模型生成'],
 data:['数据与日志','运行日志、备份、用量都在这里'],settings:['系统设置','外观、控制台、运行环境']};
const PLAT_NAME={wechat:'微信',qq:'QQ 个人号',qqofficial:'QQ 官方',discord:'Discord',telegram:'Telegram',matrix:'Matrix'};

function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));}
async function api(path,body){
  const opt={headers:{'X-Skybot':'1'}};
  if(body!==undefined){opt.method='POST';opt.headers['Content-Type']='application/json';opt.body=JSON.stringify(body);}
  const r=await fetch(path,opt);
  const data=await r.json().catch(()=>({}));
  if(!r.ok)throw new Error(data.error||('请求失败 HTTP '+r.status));
  return data;
}
let toastTimer;
function toast(msg){const t=document.getElementById('toast');t.textContent=(typeof t_==='function'?t_(msg):msg);t.classList.add('show');
  clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.classList.remove('show'),2600);}
function openModal(title,body,foot){document.getElementById('modalTitle').textContent=(typeof t_==='function'?t_(title):title);
  document.getElementById('modalBody').innerHTML=body;
  document.getElementById('modalFoot').innerHTML=foot||'';
  document.getElementById('mask').classList.add('show');}
function closeModal(){document.getElementById('mask').classList.remove('show');
  const m=document.querySelector('.modal');if(m)m.style.width='';
  if(qrTimer){clearInterval(qrTimer);qrTimer=null;}}
document.addEventListener('keydown',e=>{if(e.key==='Escape')closeModal();});

function go(page){
  document.querySelectorAll('.nav-item').forEach(b=>b.classList.toggle('active',b.dataset.page===page));
  document.querySelectorAll('.page').forEach(p=>p.classList.toggle('show',p.id==='page-'+page));
  document.getElementById('pageTitle').textContent=t_(TITLES[page][0]);
  document.getElementById('pageSub').textContent=t_(TITLES[page][1]);
  document.getElementById('content').scrollTop=0;
  closeDrawer();
  if(page==='data')loadLogs();
  if(page==='plugins'&&plugTab==='pip')loadPips();
  if(page==='plugins'&&plugTab==='market')loadMarket();
}
document.querySelector('.sidebar').addEventListener('click',e=>{
  const b=e.target.closest('.nav-item');if(b)go(b.dataset.page);});
function toggleDrawer(){const sb=document.querySelector('.sidebar');const open=sb.classList.toggle('open');document.getElementById('scrim').classList.toggle('show',open);}
function closeDrawer(){document.querySelector('.sidebar').classList.remove('open');const sc=document.getElementById('scrim');if(sc)sc.classList.remove('show');}
function globalGo(){
  const q=document.getElementById('globalSearch').value.trim().toLowerCase();
  const map={'总览':'overview','机器人':'bots','微信':'bots','qq':'bots','discord':'bots','telegram':'bots','matrix':'bots',
    '模型':'providers','提供商':'providers','插件':'plugins','pip':'plugins','配置':'profiles','人格':'persona',
    '知识':'kb','任务':'tasks','日志':'data','数据':'data','设置':'settings','主题':'settings'};
  for(const k in map)if(q.includes(k)){go(map[k]);return;}
  toast('没找到这个页面，试试搜「机器人」「插件」「日志」');
}

/* ---------- 主题 ---------- */
function setTheme(t,save){
  document.documentElement.dataset.theme=t;
  const sw=document.getElementById('darkSwitch');if(sw)sw.checked=(t==='dark');
  if(save&&S){S.config.settings.theme=t;saveSettings(true);}
}
function toggleTheme(){setTheme(document.documentElement.dataset.theme==='dark'?'light':'dark',true);}
function applyAccent(color){
  document.documentElement.style.setProperty('--blue',color);
  document.documentElement.style.setProperty('--blue-deep',color);
}

/* ---------- 启停 ---------- */
function fmtUptime(sec){
  sec=Math.max(0,Math.floor(sec));
  if(sec<60)return '已运行 '+sec+' 秒';
  if(sec<3600)return '已运行 '+Math.floor(sec/60)+' 分 '+(sec%60)+' 秒';
  return '已运行 '+Math.floor(sec/3600)+' 小时 '+Math.floor(sec%3600/60)+' 分 '+(sec%60)+' 秒';
}
/* 0.5.6 运行时间每秒跳：以服务端 uptimeSec 为基准本地递增，不等 5 秒刷新 */
let uptimeBase=null,uptimeBaseAt=0;
function tickUptime(){
  const el=document.getElementById('runSub');if(!el||!S)return;
  if(!S.running){el.textContent='全部机器人自动连接中';return;}
  if(uptimeBase===null)return;
  const sec=uptimeBase+Math.floor((Date.now()-uptimeBaseAt)/1000);
  el.textContent=fmtUptime(sec)+' · 全部机器人自动连接';
}
setInterval(tickUptime,1000);

/* ---------- 渲染 ---------- */
async function refresh(){
  try{S=await api('/api/state');}catch(e){return;}
  render();
}
function render(){
  const cfg=S.config,st=S.stats;
  document.getElementById('versionTag').textContent='v'+S.version;
  const sv=document.getElementById('sideVersion');if(sv)sv.textContent='v'+S.version;
  const gt=document.getElementById('greetTitle');if(gt){const h=new Date().getHours();gt.textContent=(h<6?'夜深了':h<12?'早上好':h<18?'下午好':'晚上好')+'，管理员';}
  const dot=document.getElementById('runDot');
  dot.className='dot'+(S.running?'':' off');
  document.getElementById('runText').textContent=S.running?'SkyBOT 正在运行':'正在启动';
  uptimeBase=S.running?(S.uptimeSec||0):null;uptimeBaseAt=Date.now();tickUptime();
  document.getElementById('badgeBots').textContent=cfg.bots.length;
  document.getElementById('badgePlugins').textContent=S.plugins.length;
  document.getElementById('badgeTasks').textContent=S.tasks.filter(t=>t.enabled).length;
  applyAccent(cfg.settings.accent||'#2f8cff');
  document.body.style.fontSize=cfg.settings.fontSize==='large'?'15.5px':cfg.settings.fontSize==='small'?'13px':'14px';
  renderOverview();renderBots();renderProviders();renderPlugins();
  renderProfiles();renderPersonas();renderKbs();renderTasks();renderData();renderSettings();
}
function statCard(lab,num,delta){return `<div class="card stat"><div class="lab">${lab}</div><div class="num">${num}</div><div class="delta">${delta}</div></div>`;}
function fmtGB(v){return (Number(v)||0).toFixed(1);} /* 内存/存储统一 GB 一位小数 */
function renderOverview(){
  const st=S.stats,cfg=S.config;
  document.getElementById('ovStats').innerHTML=
    statCard('今日消息',st.todayMessages,'累计 '+st.totalMessages+' 条')+
    statCard('在线机器人',st.onlineBots+'<small> / '+st.totalBots+'</small>',
      st.onlineBots?'连接正常':'还没连上，看机器人页状态')+
    statCard('活跃用户',st.users,'全部平台去重')+
    statCard('模型调用',st.aiCalls+'<small> 次</small>','成功率 '+st.aiOkRate+'% · '+st.tokens+' tokens');
  const max=Math.max(1,...st.days.map(d=>d.count));
  document.getElementById('chart').innerHTML=st.days.map((d,i)=>
    `<div class="bar${i===6?' today':''}"><b class="small">${d.count}</b><i style="height:${Math.max(4,d.count/max*100)}%"></i><span>${d.label}</span></div>`).join('');
  document.getElementById('platMini').innerHTML=cfg.bots.map(b=>
    `<div class="plat-row"><div class="plat-ico" style="background:${b.color}">${b.letter}</div>
     <div style="min-width:0"><div style="font-weight:600">${esc(b.name)}</div>
     <div class="muted small" style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:260px">${esc(b.status)}</div></div>
     <span class="sp"></span><span class="tag ${b.connected?'green':'gray'}">${b.connected?'在线':(b.enabled?'待连接':'未启用')}</span></div>`).join('')
    ||'<p class="muted small">还没有机器人</p>';
  document.getElementById('recentMsgs').innerHTML=st.recent.length?st.recent.slice(0,6).map(m=>
    `<div class="msg-row"><div class="avatar">${esc((PLAT_NAME[m.platform]||'?')[0])}</div>
     <div style="min-width:0"><div class="who">${esc(m.user)} <span class="tag gray">${esc(PLAT_NAME[m.platform]||m.platform)}${m.group?' · 群聊':''}</span></div>
     <div class="txt">${esc(m.text)}</div></div><time>${esc(m.time)}</time></div>`).join('')
    :'<p class="muted small" style="padding:10px 0">还没有收到消息。连上机器人后，这里会实时显示。</p>';
  document.getElementById('ovDirs').innerHTML=
    `<div class="row small"><span class="muted">内存</span><span class="sp"></span><b>${fmtGB(st.memoryUsedGB)} / ${fmtGB(st.memoryTotalGB)} GB</b></div>
     <div class="row small" style="margin-top:12px"><span class="muted">存储</span><span class="sp"></span><b>已用 ${fmtGB(st.diskUsedGB)} / ${fmtGB(st.diskTotalGB)} GB</b></div>
     <div class="row small" style="margin-top:12px"><span class="muted">数据目录</span><span class="sp"></span><b>${fmtGB(st.dataSizeGB)} GB</b></div>
     <div class="muted small" style="margin-top:6px;word-break:break-all">${esc(st.dataDir)}</div>
     <div class="row small" style="margin-top:12px"><span class="muted">日志文件</span><span class="sp"></span><b>${fmtGB(st.logSizeGB)} GB</b></div>`;
}
async function simulate(){
  const input=document.getElementById('simInput'),out=document.getElementById('simOut');
  const text=input.value.trim();if(!text)return;
  out.textContent='思考中…';
  try{const r=await api('/api/simulate',{text});
    out.textContent=r.replies.length?r.replies.join('\n\n'):'（没有回复：群聊模式下要带唤醒词，或先配好模型）';
  }catch(e){out.textContent='出错：'+e.message;}
}

/* ---------- 机器人 ---------- */
function profileName(id){const p=S.config.profiles.find(x=>x.id===id);return p?p.name:'默认配置';}
function renderBots(){
  const bots=S.config.bots;
  document.getElementById('botsOnlineTag').textContent=bots.filter(b=>b.connected).length+' 个在线';
  document.getElementById('botGrid').innerHTML=bots.map(b=>`
    <div class="card bot-card">
      <div class="bot-head"><div class="plat-ico" style="background:${b.color}">${b.letter}</div>
        <div style="min-width:0"><h3>${esc(b.name)}</h3><div class="muted small">${esc(b.platLabel)}</div></div>
        <span class="sp"></span><span class="tag ${b.connected?'green':(b.enabled?'amber':'gray')}">${b.connected?'在线':(b.enabled?'待连接':'未启用')}</span></div>
      <div class="bot-meta">
        <div><b>状态</b>${esc(b.status)}</div>
        <div><b>绑定配置</b>${esc(profileName(b.profileId))}</div>
        <div style="grid-column:1/3"><b>说明</b>${esc(b.extra)}</div>
        ${b.selfId?`<div style="grid-column:1/3"><b>账号</b>${esc(b.selfId)}</div>`:''}
        ${b.platform==='wechat'?`<div style="grid-column:1/3"><b>微信登录态</b>${b.wxLoggedIn?'已保存（本机）':'未扫码'}</div>`:''}
      </div>
      <div class="bot-foot">
        <label class="switch"><input type="checkbox" ${b.enabled?'checked':''} onchange="toggleBot('${b.id}',this.checked)"><i></i></label>
        <span class="small muted">${b.enabled?'已启用':'已停用'}</span><span class="sp"></span>
        ${b.platform==='wechat'?`<button class="btn ghost sm" onclick="wechatConnect('${b.id}')">${b.wxLoggedIn?'重新扫码':'扫码连接'}</button>`:''}
        <button class="btn ghost sm" onclick="openBotModal('${b.id}')">配置</button>
        <button class="btn danger sm" onclick="deleteBot('${b.id}')">删除</button>
      </div>
    </div>`).join('')+
    `<button class="card add-card" onclick="openAddBot()"><div><div class="plus">＋</div>新增机器人<br><span class="small">微信 / QQ / Discord / Telegram / Matrix</span></div></button>`;
}
async function toggleBot(id,on){
  const b=S.config.bots.find(x=>x.id===id);if(!b)return;
  try{await api('/api/bots/save',{bot:{...b,enabled:on}});
    toast(on?'已启用，正在连接':'已停用');
    await refresh();
  }catch(e){toast(e.message);refresh();}
}
async function deleteBot(id){
  const b=S.config.bots.find(x=>x.id===id);
  if(!confirm('删除机器人「'+b.name+'」？连接配置和登录态会一起删掉。'))return;
  await api('/api/bots/delete',{id});toast('已删除');refresh();
}
function openAddBot(){
  const plats=Object.keys(PLAT_NAME);
  openModal('新增机器人',
    '<p class="muted small" style="margin-bottom:14px">选一个平台，填好连接信息保存即可。</p>'+
    plats.map(p=>`<button class="list-item" onclick="openBotModal(null,'${p}')"><b>${PLAT_NAME[p]}</b></button>`).join(''),
    '<button class="btn ghost" onclick="closeModal()">取消</button>');
}
const BOT_FIELDS={
 wechat:[['name','机器人名字','text','微信机器人']],
 qq:[['name','机器人名字','text','QQ 个人号'],
     ['onebotReverse','反向 WebSocket 监听（对方程序连过来）','switch',''],
     ['onebotPort','反向监听端口','number','7494'],
     ['onebotForward','正向 WebSocket 地址（可选，填了就主动连过去）','text','ws://127.0.0.1:3001'],
     ['onebotToken','Access Token（可选，和对方程序填一样）','password','']],
 qqofficial:[['name','机器人名字','text','QQ 官方机器人'],
     ['appId','AppID','text','QQ 开放平台的 AppID'],
     ['appSecret','AppSecret','password','只存本机'],
     ['sandbox','沙箱环境','switch','']],
 discord:[['name','机器人名字','text','Discord 机器人'],
     ['token','Bot Token','password','开发者后台 Bot 页复制']],
 telegram:[['name','机器人名字','text','Telegram 机器人'],
     ['token','Bot Token','password','@BotFather 给的 token']],
 matrix:[['name','机器人名字','text','Matrix 机器人'],
     ['homeserver','homeserver 地址','text','如 matrix.org 或 https://matrix.example.com'],
     ['token','access token','password','客户端设置里复制']],
};
const BOT_HINT={
 wechat:'保存后点卡片上的「扫码连接」，用微信扫二维码确认。登录态只存本机。',
 qq:'SkyBOT 不是 OneBot，只是适配 OneBot v11 协议。在 LLBot / NapCat 里加反向 WS，地址填 ws://本机IP:端口。',
 qqofficial:'在 QQ 开放平台创建机器人拿到 AppID/AppSecret；把本机出口 IP 加进 IP 白名单；开通单聊/群聊能力。群里必须 @ 它才触发。',
 discord:'discord.com/developers 建应用 → Bot 页拿 Token，并打开 MESSAGE CONTENT INTENT 才能读普通频道消息。连上后配置里会给邀请链接。',
 telegram:'找 @BotFather 建机器人拿 Token。国内网络连不上时去系统设置填代理。',
 matrix:'用机器人账号在任意 Matrix 客户端登录，复制 access token 填这里。被邀请进房间会自动加入。',
};
function openBotModal(id,platform){
  const b=id?S.config.bots.find(x=>x.id===id):null;
  const plat=b?b.platform:platform;
  const fields=BOT_FIELDS[plat];
  const profileOpts=S.config.profiles.map(p=>
    `<option value="${p.id}" ${b&&b.profileId===p.id?'selected':''}>${esc(p.name)}</option>`).join('');
  let body=`<p class="muted small" style="margin-bottom:14px">${BOT_HINT[plat]}</p>`;
  for(const [key,label,type,ph] of fields){
    const val=key==='name'?(b?b.name:''):(b?(b.cfg[key]??''): '');
    const has=b&&b.cfg['has_'+key];
    if(type==='switch'){
      body+=`<div class="kv"><span>${label}</span><label class="switch"><input type="checkbox" id="bf_${key}" ${val?'checked':''}><i></i></label></div>`;
    }else{
      body+=`<div class="field"><label>${label}</label><input id="bf_${key}" type="${type}" value="${esc(val)}" placeholder="${has?'已保存，留空不改':esc(ph)}"></div>`;
    }
  }
  body+=`<div class="field"><label>绑定配置文件</label><select id="bf_profile">${profileOpts}</select>
    <div class="hint">模型和人格在配置文件里选，这里不用填 Key。</div></div>`;
  if(b&&b.inviteUrl)body+=`<div class="field"><label>邀请 Bot 进服务器</label><input readonly value="${esc(b.inviteUrl)}" onclick="this.select()"></div>`;
  if(b&&plat==='wechat'&&b.wxLoggedIn)
    body+=`<button class="btn danger sm" onclick="wechatDisconnect('${b.id}')">断开微信并清除登录态</button>`;
  openModal((b?'配置 · ':'新增 · ')+PLAT_NAME[plat],body,
    `<button class="btn ghost" onclick="closeModal()">取消</button>
     <button class="btn" onclick="saveBot('${id||''}','${plat}')">保存</button>`);
}
async function saveBot(id,plat){
  const cfg={};let name='';
  for(const [key,label,type] of BOT_FIELDS[plat]){
    const el=document.getElementById('bf_'+key);
    const val=type==='switch'?el.checked:(type==='number'?parseInt(el.value||'0'):el.value.trim());
    if(key==='name')name=val;else cfg[key]=val;
  }
  try{
    await api('/api/bots/save',{bot:{id:id||undefined,platform:plat,name,
      enabled:id?S.config.bots.find(x=>x.id===id).enabled:true,
      profileId:document.getElementById('bf_profile').value,cfg}});
    closeModal();toast('已保存，正在重连');refresh();
  }catch(e){toast(e.message);}
}
async function wechatConnect(id){
  try{
    await api('/api/bots/wechat-connect',{id});
    openModal('微信扫码连接','<div id="qrBox" style="text-align:center"><p class="muted">正在申请二维码…</p></div>',
      '<button class="btn ghost" onclick="closeModal()">关闭</button>');
    const poll=async()=>{
      await refresh();
      const b=S.config.bots.find(x=>x.id===id);
      const box=document.getElementById('qrBox');
      if(!box){clearInterval(qrTimer);qrTimer=null;return;}
      if(b.connected){
        box.innerHTML='<p style="font-size:16px;font-weight:700;color:var(--green)">已连接</p><p class="muted small" style="margin-top:8px">'+esc(b.status)+'</p>';
        clearInterval(qrTimer);qrTimer=null;toast('微信已连接');return;
      }
      let html='';
      if(b.qrContent){
        const r=await api('/api/qr?content='+encodeURIComponent(b.qrContent));
        html='<div class="qr-real">'+r.svg+'</div>';
      }
      html+='<p class="muted small" style="margin-top:10px">'+esc(b.status)+'</p>';
      if(b.status.includes('数字')){
        html+=`<div class="row" style="margin-top:12px;justify-content:center">
          <input id="wxVerify" style="width:160px;text-align:center" placeholder="微信里显示的数字">
          <button class="btn" onclick="wechatVerify('${id}')">提交</button></div>`;
      }
      box.innerHTML=html;
    };
    poll();qrTimer=setInterval(poll,2000);
  }catch(e){toast(e.message);}
}
async function wechatVerify(id){
  const code=document.getElementById('wxVerify').value.trim();
  if(!code)return;
  try{await api('/api/bots/wechat-verify',{id,code});toast('已提交，正在验证');}
  catch(e){toast(e.message);}
}
async function wechatDisconnect(id){
  if(!confirm('断开微信并清除本机登录态？下次要重新扫码。'))return;
  await api('/api/bots/wechat-disconnect',{id});closeModal();toast('已断开');refresh();
}

/* ---------- 提供商 ---------- */
document.getElementById('provTabs').addEventListener('click',e=>{
  const b=e.target.closest('button');if(!b)return;
  provTab=b.dataset.t;
  document.querySelectorAll('#provTabs button').forEach(x=>x.classList.toggle('active',x===b));
  renderProviders();
});
const PROV_TYPE={chat:'对话',embed:'向量',media:'语音/生图'};
function renderProviders(){
  const list=S.config.providers.filter(p=>p.type===provTab);
  document.getElementById('provList').innerHTML=list.length?list.map(p=>`
    <div class="card"><div class="row"><h3>${esc(p.name)}</h3>
      <span class="tag ${p.enabled?'green':'gray'}">${p.enabled?'已启用':'未启用'}</span>
      ${p.hasKey?'<span class="tag">Key 已填</span>':'<span class="tag amber">没填 Key</span>'}
      <span class="sp"></span>
      <button class="btn ghost sm" onclick="testProvider('${p.id}')">试聊</button>
      <button class="btn ghost sm" onclick="openProviderModal('${p.id}')">配置</button>
      <button class="btn danger sm" onclick="deleteProvider('${p.id}')">删除</button></div>
      <p class="desc">${esc(p.baseUrl)}</p>
      <p class="desc">模型：${esc((p.models||[]).join('、')||'（点配置获取模型列表）')}</p></div>`).join('')
    :'<div class="card"><p class="muted">这个类型还没有提供商，点右上角新增。</p></div>';
  const rows=[];
  for(const p of S.config.providers)for(const m of p.models||[])
    rows.push(`<tr><td><b>${esc(m)}</b></td><td>${esc(p.name)}</td><td>${PROV_TYPE[p.type]||p.type}</td>
      <td><span class="tag ${p.enabled?'green':'gray'}">${p.enabled?'可用':'未启用'}</span></td>
      <td><button class="btn ghost sm" onclick="testProvider('${p.id}','${esc(m)}')">测试</button></td></tr>`);
  document.getElementById('modelRows').innerHTML=rows.join('')||'<tr><td colspan="5" class="muted">还没有模型</td></tr>';
}
function openProviderModal(id){
  const p=id?S.config.providers.find(x=>x.id===id):null;
  openModal(p?'配置提供商':'新增提供商',`
    <div class="field"><label>名称</label><input id="pf_name" value="${esc(p?p.name:'')}" placeholder="如 DeepSeek / 我的中转"></div>
    <div class="field"><label>类型</label><select id="pf_type">
      <option value="chat" ${p&&p.type==='chat'?'selected':''}>对话模型</option>
      <option value="embed" ${p&&p.type==='embed'?'selected':''}>向量 / 重排</option>
      <option value="media" ${p&&p.type==='media'?'selected':''}>语音与生图</option></select></div>
    <div class="field"><label>接口地址（OpenAI 兼容）</label><input id="pf_url" value="${esc(p?p.baseUrl:'')}" placeholder="https://api.deepseek.com">
      <div class="hint">填到域名或 /v1 都行，程序会自动补。</div></div>
    <div class="field"><label>API Key</label><input id="pf_key" type="password" placeholder="${p&&p.hasKey?'已保存，留空不改':'sk-…（本地 Ollama 可留空）'}">
      <div class="hint">只存本机 skybot-data/config.json，不写日志。</div></div>
    <div class="field"><label>模型列表（一行一个）</label><textarea id="pf_models" rows="4">${esc(p?(p.models||[]).join('\n'):'')}</textarea></div>
    <div class="kv"><span>启用</span><label class="switch"><input type="checkbox" id="pf_enabled" ${!p||p.enabled?'checked':''}><i></i></label></div>`,
    `<button class="btn ghost" onclick="fetchModels('${id||''}')">获取模型列表</button>
     <button class="btn ghost" onclick="closeModal()">取消</button>
     <button class="btn" onclick="saveProvider('${id||''}')">保存</button>`);
}
async function fetchModels(id){
  toast('正在获取模型列表…');
  try{
    const r=await api('/api/providers/models',{id:id||undefined,
      baseUrl:document.getElementById('pf_url').value.trim(),
      apiKey:document.getElementById('pf_key').value.trim()});
    document.getElementById('pf_models').value=r.models.join('\n');
    toast('拿到 '+r.models.length+' 个模型');
  }catch(e){toast('获取失败：'+e.message);}
}
async function saveProvider(id){
  try{
    await api('/api/providers/save',{provider:{id:id||undefined,
      name:document.getElementById('pf_name').value.trim(),
      type:document.getElementById('pf_type').value,
      baseUrl:document.getElementById('pf_url').value.trim(),
      apiKey:document.getElementById('pf_key').value.trim(),
      models:document.getElementById('pf_models').value,
      enabled:document.getElementById('pf_enabled').checked}});
    closeModal();toast('提供商已保存');refresh();
  }catch(e){toast(e.message);}
}
async function deleteProvider(id){
  if(!confirm('删除这个提供商？绑定它的配置文件会失去模型。'))return;
  await api('/api/providers/delete',{id});toast('已删除');refresh();
}
async function testProvider(id,model){
  toast('正在试聊…');
  try{const r=await api('/api/providers/test',{id,model});
    toast('模型回复「'+r.reply+'」（'+r.seconds+' 秒）');
  }catch(e){toast('试聊失败：'+e.message);}
}

/* ---------- 插件 ---------- */
document.getElementById('plugTabs').addEventListener('click',e=>{
  const b=e.target.closest('button');if(!b)return;
  plugTab=b.dataset.t;
  document.querySelectorAll('#plugTabs button').forEach(x=>x.classList.toggle('active',x===b));
  for(const t of ['installed','market','pip'])
    document.getElementById('plug-'+t).style.display=t===plugTab?'':'none';
  if(plugTab==='pip')loadPips();
  if(plugTab==='market')loadMarket();
});
const PLUG_COLORS=['#2f8cff','#f5a623','#7c6cf0','#17b8a6','#ef5b6b','#22b573'];
function renderDrawerPanels(){
  const box=document.getElementById('drawerPanels');
  if(!box||!S)return;
  const panels=(S.plugins||[]).filter(p=>p.enabled&&p.hasPages);
  box.innerHTML=panels.map(p=>`<button class="nav-item" onclick="closeDrawer();openPluginPanel('${p.id}')"><svg class="ic" viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="3"/><path d="M3 9h18"/></svg><span>${esc(p.displayName||p.name)}</span></button>`).join('');
}
function renderPlugins(){
  renderDrawerPanels();
  document.getElementById('plugGrid').innerHTML=S.plugins.length?S.plugins.map((p,i)=>`
    <div class="card bot-card"><div class="bot-head">
      <div class="plug-ico" style="background:${PLUG_COLORS[i%PLUG_COLORS.length]}">
        <svg viewBox="0 0 24 24" fill="none" stroke-width="1.9" stroke-linecap="round"><path d="M9 3v4M15 3v4M6 7h12v4a6 6 0 0 1-12 0zM12 17v4"/></svg></div>
      <div style="min-width:0"><h3>${esc(p.displayName||p.name)}</h3><div class="muted small">v${esc(p.version)} · ${esc(p.author||'未知作者')}</div></div></div>
      <p class="desc" style="margin:12px 0">${esc(p.description||'')}</p>
      <div class="row" style="flex-wrap:wrap;gap:6px">
        <span class="tag">${p.format==='astrbot'?'AstrBot 插件':'SkyBOT 插件'}</span>
        ${(p.requirements||[]).map(x=>`<span class="tag gray">依赖 ${esc(x)}</span>`).join('')}
        ${(p.permissions||[]).map(x=>`<span class="tag gray">${esc(x)}</span>`).join('')}</div>
      <div class="bot-foot" style="margin-top:14px;flex-wrap:wrap;gap:8px">
        <label class="switch"><input type="checkbox" ${p.enabled?'checked':''} onchange="togglePlugin('${p.id}',this.checked)"><i></i></label>
        <span class="small muted">${p.enabled?'已启用':'已停用'}</span><span class="sp"></span>
        ${p.hasPages?`<button class="btn sm" onclick="openPluginPanel('${p.id}')">扩展面板</button>`:''}
        ${p.hasSchema?`<button class="btn ghost sm" onclick="openPluginConfig('${p.id}')">配置</button>`:''}
        ${(window._plugUpdates||[]).filter(u=>u.id===p.id).map(u=>`<button class="btn sm" onclick="updatePlugins([window._plugUpdates.find(x=>x.id===p.id)])">更新到 v${esc(u.newVersion)}</button>`).join('')}
        <button class="btn ghost sm" onclick="reloadPlugin('${p.id}')">重载</button>
        <button class="btn danger sm" onclick="deletePlugin('${p.id}')">卸载</button>
      </div></div>`).join('')
    :'<div class="card"><p class="muted">还没有插件：去插件市场（SkyBOT / AstrBot）装，或填链接导入。</p></div>';
}
function openPluginPanel(id){
  const p=S.plugins.find(x=>x.id===id);if(!p||!p.hasPages)return;
  const pages=p.pages||[];
  const sel=pages.length>1?`<div class="field"><label>面板页面</label>
    <select onchange="switchPluginPage('${id}',this.value)">${pages.map(pg=>
      `<option value="${esc(pg.name)}">${esc(pg.title||pg.name)}</option>`).join('')}</select></div>`:'';
  openModal('扩展面板 · '+(p.displayName||p.name),
    sel+`<iframe id="plugPanelFrame" sandbox="allow-scripts allow-same-origin allow-forms"
      src="/plugin-pages/${encodeURIComponent(id)}/${encodeURIComponent(pages[0].name)}/?t=${Date.now()}"
      style="width:100%;height:520px;border:1px solid var(--border,#d7e6f5);border-radius:12px;background:#fff"></iframe>`,
    `${(window._plugUpdates||[]).filter(u=>u.id===id).map(u=>`<button class="btn" onclick="closeModal();updatePlugins([window._plugUpdates.find(x=>x.id===id)])">更新到 v${esc(u.newVersion)}</button>`).join('')}
     <button class="btn ghost" onclick="closeModal();reloadPlugin(id)">重载</button>
     <button class="btn ghost" onclick="closeModal()">关闭</button>`);
  const m=document.querySelector('.modal');if(m)m.style.width='880px';
}
function switchPluginPage(id,page){
  document.getElementById('plugPanelFrame').src=
    '/plugin-pages/'+encodeURIComponent(id)+'/'+encodeURIComponent(page)+'/?t='+Date.now();
}
let plugCfgId='';
async function openPluginConfig(id){
  try{
    const r=await api('/api/plugins/config?id='+encodeURIComponent(id));
    plugCfgId=id;
    const fields=renderSchemaFields(r.schema||{},r.config||{},'');
    openModal('插件配置 · '+r.name,
      fields||'<p class="muted">这个插件没有可配置项（没带 _conf_schema.json）。</p>',
      `<button class="btn ghost" onclick="closeModal()">取消</button>
       <button class="btn" onclick="savePluginConfig()">保存配置</button>`);
  }catch(e){toast('读插件配置失败：'+e.message);}
}
function renderSchemaFields(schema,config,prefix){
  return Object.keys(schema).map(key=>{
    const spec=schema[key]||{},path=prefix?prefix+'.'+key:key;
    const val=config?config[key]:undefined;
    const label=esc(spec.description||key);
    const hint=spec.hint?`<div class="hint">${esc(spec.hint)}</div>`:'';
    const typ=spec.type||'string';
    if(typ==='object'&&spec.items){
      return `<div class="field"><label>${label}</label>${hint}
        <div style="border:1px solid var(--border,#d7e6f5);border-radius:12px;padding:12px">
        ${renderSchemaFields(spec.items,val||{},path)}</div></div>`;
    }
    if(spec.options&&spec.options.length){
      const opts=spec.options.map(o=>{
        const v=(o&&typeof o==='object')?(o.value!==undefined?o.value:o.label):o;
        const t=(o&&typeof o==='object')?(o.label||o.value):o;
        return `<option value="${esc(v)}" ${String(val)===String(v)?'selected':''}>${esc(t)}</option>`;}).join('');
      return `<div class="field"><label>${label}</label>
        <select data-cfg-path="${esc(path)}" data-cfg-type="${esc(typ)}">${opts}</select>${hint}</div>`;
    }
    if(typ==='bool'){
      return `<div class="field"><label>${label}</label>
        <label class="switch"><input type="checkbox" data-cfg-path="${esc(path)}"
        data-cfg-type="bool" ${val?'checked':''}><i></i></label>${hint}</div>`;
    }
    if(typ==='int'||typ==='float'){
      return `<div class="field"><label>${label}</label>
        <input type="number" step="${typ==='int'?'1':'any'}" data-cfg-path="${esc(path)}"
        data-cfg-type="${typ}" value="${esc(val===undefined?'':val)}">${hint}</div>`;
    }
    if(typ==='text'){
      return `<div class="field"><label>${label}</label>
        <textarea rows="4" data-cfg-path="${esc(path)}" data-cfg-type="text">${esc(val||'')}</textarea>${hint}</div>`;
    }
    if(typ==='list'||typ==='dict'||typ==='template_list'){
      return `<div class="field"><label>${label}</label>
        <textarea rows="4" data-cfg-path="${esc(path)}" data-cfg-type="${typ}">${esc(JSON.stringify(val===undefined?(typ==='dict'?{}:[]):val,null,1))}</textarea>
        <div class="hint">${typ==='template_list'?'模板列表，填 JSON 数组。':'填 JSON。'}${spec.hint?' '+esc(spec.hint):''}</div></div>`;
    }
    return `<div class="field"><label>${label}</label>
      <input data-cfg-path="${esc(path)}" data-cfg-type="${esc(typ)}"
      value="${esc(val===undefined?'':val)}" placeholder="${typ==='file'?'填文件路径':''}">${hint}</div>`;
  }).join('');
}
async function savePluginConfig(){
  const config={};
  try{
    document.querySelectorAll('[data-cfg-path]').forEach(el=>{
      const path=el.dataset.cfgPath.split('.'),typ=el.dataset.cfgType;
      let v;
      if(typ==='bool')v=el.checked;
      else if(typ==='int')v=parseInt(el.value||'0',10);
      else if(typ==='float')v=parseFloat(el.value||'0');
      else if(typ==='list'||typ==='dict'||typ==='template_list'){
        v=JSON.parse(el.value||(typ==='dict'?'{}':'[]'));
      }else v=el.value;
      let cur=config;
      path.forEach((k,i)=>{if(i===path.length-1)cur[k]=v;
        else{cur[k]=cur[k]||{};cur=cur[k];}});
    });
  }catch(e){toast('配置 JSON 格式不对：'+e.message);return;}
  try{
    await api('/api/plugins/config',{id:plugCfgId,config});
    closeModal();toast('插件配置已保存，运行中的插件已同步');refresh();
  }catch(e){toast('保存失败：'+e.message);}
}
async function togglePlugin(id,on){
  await api('/api/plugins/toggle',{id,enabled:on});
  toast(on?'插件已启用':'插件已停用');refresh();
}
let _plugUpdateChecked=false;
async function checkPluginUpdates(manual){
  if(!manual&&_plugUpdateChecked)return;
  _plugUpdateChecked=true;
  try{
    const r=await api('/api/plugins/check-updates');
    window._plugUpdates=r.updates||[];
    renderPlugins();
    if(!window._plugUpdates.length){if(manual)toast('插件已是最新');return;}
    const sig=window._plugUpdates.map(u=>u.id+':'+u.newVersion).join(',');
    if(!manual&&localStorage.getItem('plugUpdateDismissed')===sig)return;
    const rows=window._plugUpdates.map((u,i)=>`<label style="display:flex;gap:8px;align-items:center;padding:6px 0"><input type="checkbox" class="plug-upd-check" data-i="${i}" checked><span>${esc(u.name)} v${esc(u.version)} → v${esc(u.newVersion)}</span></label>`).join('');
    openModal('插件有更新（'+window._plugUpdates.length+' 个）',
      '<p class="muted small">启动检查发现以下插件有新版本，勾选后点选择更新，或一键全部更新。</p>'+rows,
      `<button class="btn ghost" onclick="dismissPluginUpdates('${sig}')">不更新</button>
       <button class="btn ghost" onclick="updateSelectedPlugins()">选择更新</button>
       <button class="btn" onclick="updatePlugins(window._plugUpdates)">一键更新</button>`);
  }catch(e){if(manual)toast('检查插件更新失败：'+e.message);}
}
function dismissPluginUpdates(sig){
  localStorage.setItem('plugUpdateDismissed',sig);closeModal();
}
async function updateSelectedPlugins(){
  const sel=[...document.querySelectorAll('.plug-upd-check')]
    .filter(x=>x.checked).map(x=>window._plugUpdates[Number(x.dataset.i)]);
  if(!sel.length){toast('没选插件');return;}
  updatePlugins(sel);
}
async function updatePlugins(list){
  closeModal();
  let ok=0;const fails=[];
  for(const u of list){
    try{await runInstallJob('/api/plugins/install-link',{repo:u.link},'更新插件 '+u.name);ok++;}
    catch(e){fails.push(u.name+'：'+e.message);}
  }
  window._plugUpdates=(window._plugUpdates||[]).filter(u=>!list.includes(u));
  toast('插件更新完成 '+ok+' 个'+(fails.length?'，失败：'+fails.join('；'):''));
  await refresh();
}
async function reloadPlugin(id){
  try{await api('/api/plugins/reload',{id});toast('插件已重载');refresh();}
  catch(e){toast('重载失败：'+e.message);}
}
async function deletePlugin(id){
  if(!confirm('卸载插件 '+id+'？插件文件和它的配置会删掉。'))return;
  await api('/api/plugins/delete',{id});toast('已卸载');refresh();
}
function fileToBase64(file){return new Promise((res,rej)=>{
  const r=new FileReader();
  r.onload=()=>res(r.result.split(',')[1]);
  r.onerror=rej;r.readAsDataURL(file);});}

/* 插件安装实时进度：下载/解压/pip 依赖全程进度条 + 日志流 */
async function runInstallJob(path,body,title){
  openModal(title,`
    <div id="instStage" style="font-weight:600;margin-bottom:8px">准备中…</div>
    <div class="progress"><i id="instBar" style="width:0%"></i></div>
    <div id="instPct" class="hint" style="margin:6px 0">0%</div>
    <pre id="instLog" style="max-height:240px;overflow:auto;background:var(--card2);border:1px solid var(--line);border-radius:12px;padding:10px;font-size:12px;line-height:1.55;white-space:pre-wrap;word-break:break-all;margin:0"></pre>`,
    `<button class="btn ghost" id="instCancel" onclick="cancelInstall()">取消安装</button>
     <button class="btn ghost" id="instClose" onclick="closeModal()" disabled>安装中…</button>`);
  const r=await api(path,Object.assign({},body,{async:true}));
  window._instJobId=r.jobId;
  let seen=0;
  while(true){
    await new Promise(res=>setTimeout(res,400));
    const j=await api('/api/plugins/install-progress?id='+encodeURIComponent(r.jobId));
    const bar=document.getElementById('instBar');if(!bar)throw new Error('已关闭进度窗口，安装仍在后台进行');
    bar.style.width=j.percent+'%';
    document.getElementById('instStage').textContent=j.stage;
    document.getElementById('instPct').textContent=j.percent+'%';
    const logEl=document.getElementById('instLog');
    if(j.logs.length>seen){
      logEl.textContent+=j.logs.slice(seen).join('\n')+'\n';
      seen=j.logs.length;logEl.scrollTop=logEl.scrollHeight;
    }
    if(j.status==='done'){
      const c=document.getElementById('instClose');
      c.disabled=false;c.textContent='完成';
      return j.result;
    }
    if(j.status==='cancelled'){
      const c=document.getElementById('instClose');
      c.disabled=false;c.textContent='关闭';
      const x=document.getElementById('instCancel');if(x)x.disabled=true;
      throw new Error('已取消安装');
    }
    if(j.status==='error'){
      const c=document.getElementById('instClose');
      c.disabled=false;c.textContent='关闭';
      throw new Error(j.error||'安装失败');
    }
  }
}
async function cancelInstall(){
  const b=document.getElementById('instCancel');
  if(b){b.disabled=true;b.textContent='正在取消…';}
  try{await api('/api/plugins/install-cancel',{id:window._instJobId});}catch(e){}
}
async function installPluginFile(input){
  const f=input.files[0];if(!f)return;
  try{const r=await runInstallJob('/api/plugins/install-zip',
      {dataBase64:await fileToBase64(f)},'安装插件');
    toast('插件「'+r.name+'」已安装'+(r.note?'（'+r.note+'）':''));
  }catch(e){toast('安装失败：'+e.message);}
  input.value='';refresh();
}
function openPluginModal(){
  openModal('填链接导入插件',`
    <div class="field"><label>GitHub 仓库或 zip 链接</label>
    <input id="plugRepo" placeholder="https://github.com/作者/仓库 或 https://…/插件.zip">
    <div class="hint">填仓库地址会先下最新 Release 里的 zip，没有 Release 就下仓库源码（metadata.yaml + main.py）；也可直接填 zip 下载链接。插件市场里也能切换 SkyBOT / AstrBot 市场直接安装。声明的依赖会自动 pip 装。</div></div>`,
    `<button class="btn ghost" onclick="closeModal()">取消</button>
     <button class="btn" onclick="installPluginGithub()">下载并导入</button>`);
}
async function installPluginGithub(){
  const repo=document.getElementById('plugRepo').value.trim();if(!repo)return;
  try{const r=await runInstallJob('/api/plugins/install-link',{repo},'下载并导入插件');
    toast('插件「'+r.name+'」已导入'+(r.note?'（'+r.note+'）':''));
  }catch(e){toast('导入失败：'+e.message);}
  refresh();
}
let marketSource='skybot';
document.getElementById('marketSourceTabs').addEventListener('click',e=>{
  const b=e.target.closest('button');if(!b)return;
  marketSource=b.dataset.src;
  document.querySelectorAll('#marketSourceTabs button').forEach(x=>x.classList.toggle('active',x===b));
  loadMarket();
});

/* 市场卡片图片：icon/logo/cover/avatar/作者头像/GitHub logo.png 推导，失败逐个换，兜底首字母色块 */
function marketImgCands(p){
  const out=[];const push=u=>{if(u&&typeof u==='string'&&/^https?:\/\//.test(u)&&!out.includes(u))out.push(u);};
  [p.icon,p.logo,p.cover,p.image,p.thumbnail,p.avatar,p.ownerAvatar,p.author_avatar,p.avatar_url].forEach(push);
  const m=String(p.repo||p.downloadUrl||'').match(/github\.com[/:]([\w.-]+)\/([\w.-]+?)(?:\.git)?(?:[/?#]|$)/);
  if(m){push('https://raw.githubusercontent.com/'+m[1]+'/'+m[2]+'/HEAD/logo.png');
    push('https://raw.githubusercontent.com/'+m[1]+'/'+m[2]+'/HEAD/icon.png');
    push('https://github.com/'+m[1]+'.png?size=96');}
  else if(p.author)push('https://github.com/'+encodeURIComponent(p.author)+'.png?size=96');
  return out;
}
function marketImgErr(img){
  let c=[];try{c=JSON.parse(img.dataset.cands||'[]');}catch(e){}
  c.shift();
  if(c.length){img.dataset.cands=JSON.stringify(c);img.src=c[0];}
  else img.remove(); /* 露出底下首字母/云朵占位 */
}
function marketImgHtml(p,i){
  const name=String(p.displayName||p.name||p.id||'?');
  const cands=marketImgCands(p);
  const cloud='<svg class="ph-cloud" viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="1.9" stroke-linecap="round"><path d="M7 18h10a4 4 0 0 0 .6-7.95A5.5 5.5 0 0 0 7.2 8.6 4.5 4.5 0 0 0 7 18z"/></svg>';
  const letter=/[\u4e00-\u9fffA-Za-z0-9]/.test(name[0]||'')?esc(name[0].toUpperCase()):cloud;
  return `<div class="plug-img-wrap" style="background:${PLUG_COLORS[i%PLUG_COLORS.length]}" aria-hidden="true"><span>${letter}</span>`
    +(cands.length?`<img loading="lazy" alt="" width="52" height="52" src="${esc(cands[0])}" data-cands="${esc(JSON.stringify(cands))}" onerror="marketImgErr(this)">`:'')
    +'</div>';
}
async function loadMarket(){
  const note=document.getElementById('marketNote'),grid=document.getElementById('marketGrid');
  const q=(document.getElementById('marketSearch').value||'').trim();
  note.textContent=marketSource==='astrbot'
    ?'正在加载 AstrBot 官方插件市场…'
    :'正在加载 SkyBOT 市场（GitHub topic：skybot-plugin）…';
  grid.innerHTML=Array.from({length:6},()=>'<div class="card skel-card"><div class="skeleton" style="width:52px;height:52px;border-radius:14px"></div><div class="skeleton skel-line"></div><div class="skeleton skel-line short"></div></div>').join('');
  try{
    const r=await api('/api/plugins/market?source='+marketSource
      +'&q='+encodeURIComponent(q)+'&limit=60');
    note.textContent=(r.note||'')+' 共 '+r.total+' 个'
      +(r.total>(r.items||[]).length?'，先显示前 '+(r.items||[]).length+' 个，可搜索缩小范围。':'。');
    grid.innerHTML=(r.items||[]).map((p,i)=>`
      <div class="card market-card"><div class="market-head">
        ${marketImgHtml(p,i)}
        <div class="market-title"><h3 title="${esc(p.displayName||p.name||p.id)}">${esc(p.displayName||p.name||p.id)}</h3>
        <div class="market-meta">${esc(p.author||'未知作者')}${p.version?' · v'+esc(p.version):''} · ★ ${esc(p.stars||0)}</div></div></div>
        <p class="market-desc">${esc(p.description||'')}</p>
        <div class="market-foot"><span class="tag">${p.format==='astrbot'?'AstrBot 插件':'SkyBOT 插件'}</span><span class="sp"></span>
        ${isMarketInstalled(p)?'<button class="btn sm" disabled style="opacity:.55;cursor:not-allowed">已安装</button>':`<button class="btn sm" onclick="installMarket('${esc(p.downloadUrl||p.repo||'')}')">安装</button>`}</div></div>`).join('')
      ||'<p class="muted">'+(q?'没搜到匹配的插件，换个关键词试试。'
        :(marketSource==='astrbot'?'AstrBot 市场暂时没有插件条目。'
          :'市场里暂时没有 SkyBOT 插件（GitHub 上带 skybot-plugin topic 的仓库会出现在这里）'))+'</p>';
  }catch(e){note.textContent='市场加载失败：'+e.message;}
}
function isMarketInstalled(p){
  if(!S||!S.plugins)return false;
  const pid=String(p.id||p.name||'').toLowerCase();
  const repo=String(p.repo||p.downloadUrl||'').toLowerCase();
  return S.plugins.some(x=>{
    const xid=String(x.id||'').toLowerCase();
    const xname=String(x.name||'').toLowerCase();
    return (pid&&(xid===pid||xname===pid||xid.endsWith(pid)||pid.endsWith(xid)))
      ||(repo&&xid&&repo.includes(xid));
  });
}
async function installMarket(link){
  if(!link){toast('这个插件没给仓库或下载地址');return;}
  try{const r=await runInstallJob('/api/plugins/install-link',{repo:link},'安装插件');
    toast('插件「'+r.name+'」已安装'+(r.note?'（'+r.note+'）':''));}
  catch(e){toast('安装失败：'+e.message);}
  await refresh();loadMarket();
}
async function loadPips(){
  try{const r=await api('/api/pip/list');renderPips(r.packages);}catch(e){}
}
function renderPips(pkgs){
  document.getElementById('pipRows').innerHTML=pkgs.length?pkgs.map(p=>
    `<tr><td><b>${esc(p.name)}</b></td><td>${esc(p.version)}</td><td>${p.size} MB</td>
     <td><button class="btn danger sm" onclick="pipRemove('${esc(p.name)}')">卸载</button></td></tr>`).join('')
    :'<tr><td colspan="4" class="muted">还没装过库</td></tr>';
}
async function pipInstall(){
  const spec=document.getElementById('pipInput').value.trim();if(!spec)return;
  toast('pip 正在安装 '+spec+'，稍等…');
  try{const r=await api('/api/pip/install',{spec,
      mirror:document.getElementById('pipMirror').value});
    renderPips(r.packages);toast(spec+' 安装完成');
  }catch(e){toast(e.message);}
}
function quickPip(n){document.getElementById('pipInput').value=n;pipInstall();}
async function pipRemove(name){
  if(!confirm('卸载库 '+name+'？依赖它的插件可能用不了。'))return;
  const r=await api('/api/pip/uninstall',{name});
  renderPips(r.packages);toast(r.ok?'已卸载':'没找到这个库');
}

/* ---------- 配置文件 ---------- */
function modelOptions(selProv,selModel){
  let html='';
  for(const p of S.config.providers.filter(x=>x.type==='chat'))
    for(const m of p.models||[])
      html+=`<option value="${p.id}|${esc(m)}" ${p.id===selProv&&m===selModel?'selected':''}>${esc(m)}（${esc(p.name)}）</option>`;
  return html||'<option value="">（先去模型提供商页配好模型）</option>';
}
function renderProfiles(){
  const profiles=S.config.profiles;
  if(!curProfile||!profiles.find(p=>p.id===curProfile))curProfile=profiles[0].id;
  document.getElementById('profileList').innerHTML=profiles.map(p=>`
    <button class="list-item ${p.id===curProfile?'active':''}" onclick="curProfile='${p.id}';renderProfiles()">
      <div style="min-width:0"><div style="font-weight:600">${esc(p.name)}</div>
      <div class="muted small">${esc(p.model||'未选模型')} · ${esc(personaName(p.personaId))}</div></div>
      <span class="sp"></span><span class="tag gray">${S.config.bots.filter(b=>b.profileId===p.id).length} 个机器人</span>
    </button>`).join('');
  const p=profiles.find(x=>x.id===curProfile);
  document.getElementById('profileEditor').innerHTML=`
    <div class="row"><h3>${esc(p.name)}</h3><span class="sp"></span>
      <button class="btn ghost sm" onclick="copyProfile()">复制</button>
      <button class="btn danger sm" onclick="deleteProfile()">删除</button></div>
    <div style="height:16px"></div>
    <div class="grid g2">
      <div class="field"><label>配置名称</label><input id="pr_name" value="${esc(p.name)}"></div>
      <div class="field"><label>对话模型</label><select id="pr_model">${modelOptions(p.providerId,p.model)}</select>
        <div class="hint">只选已配好的模型，Key 在「模型提供商」里填。</div></div>
      <div class="field"><label>备用模型（主模型失败时自动切）</label><select id="pr_backup">
        <option value="">不设备用</option>${modelOptions(p.backupProviderId,p.backupModel)}</select></div>
      <div class="field"><label>人格设定</label><select id="pr_persona">
        ${S.config.personas.map(x=>`<option value="${x.id}" ${x.id===p.personaId?'selected':''}>${esc(x.name)}</option>`).join('')}</select></div>
      <div class="field"><label>唤醒词</label><input id="pr_wake" value="${esc(p.wakeWords||'')}">
        <div class="hint">多个用逗号隔开；私聊不用唤醒词也能回。</div></div>
      <div class="field"><label>管理员 ID</label><input id="pr_admin" value="${esc(p.adminIds||'')}" placeholder="如 10001, 10002"></div>
      <div class="field"><label>上下文轮数</label><select id="pr_rounds">
        ${[0,5,10,20,40].map(n=>`<option value="${n}" ${p.contextRounds===n?'selected':''}>${n===0?'不带上下文':n+' 轮'}</option>`).join('')}</select></div>
      <div class="field"><label>回复风格</label><select id="pr_style">
        ${['自然口语','简洁直接','详细完整'].map(x=>`<option ${p.style===x?'selected':''}>${x}</option>`).join('')}</select></div>
    </div>
    <div class="field"><label>关键词回复（每行一条：关键词=回复）</label>
      <textarea id="pr_keywords" rows="3" placeholder="在吗=在的，有什么事？">${esc((p.keywordReplies||[]).map(k=>k.k+'='+k.v).join('\n'))}</textarea></div>
    <div class="field"><label>入群欢迎语（QQ 个人号，留空不发）</label><input id="pr_welcome" value="${esc(p.welcome||'')}"></div>
    <div class="kv"><span>群聊只回 @ 我的消息（或带唤醒词）</span><label class="switch"><input type="checkbox" id="pr_groupAt" ${p.groupOnlyAt?'checked':''}><i></i></label></div>
    <div class="kv"><span>启用知识库检索</span><label class="switch"><input type="checkbox" id="pr_kb" ${p.kbEnabled?'checked':''}><i></i></label></div>
    <div class="kv"><span>启用语音回复（需配语音提供商，暂未接通）</span><label class="switch"><input type="checkbox" id="pr_voice" ${p.voiceEnabled?'checked':''}><i></i></label></div>
    <div class="kv"><span>生图（/画图 指令，需配生图提供商）</span><label class="switch"><input type="checkbox" id="pr_image" ${p.imageEnabled?'checked':''}><i></i></label></div>
    <div class="row" style="margin-top:18px;justify-content:flex-end;gap:10px">
      <button class="btn ghost" onclick="chatTest()">试聊一句</button>
      <button class="btn" onclick="saveProfile()">保存并生效</button></div>
    <div class="chat-box" id="profileChatOut" style="margin-top:14px;display:none"></div>`;
}
function personaName(id){const p=S.config.personas.find(x=>x.id===id);return p?p.name:'默认助手';}
async function saveProfile(){
  const [prov,model]=(document.getElementById('pr_model').value||'|').split('|');
  const [bprov,bmodel]=(document.getElementById('pr_backup').value||'|').split('|');
  const keywords=document.getElementById('pr_keywords').value.split('\n')
    .map(l=>l.trim()).filter(l=>l.includes('='))
    .map(l=>({k:l.split('=')[0].trim(),v:l.split('=').slice(1).join('=').trim()}));
  try{
    await api('/api/profiles/save',{profile:{id:curProfile,
      name:document.getElementById('pr_name').value.trim()||'未命名配置',
      providerId:prov,model,backupProviderId:bprov||'',backupModel:bmodel||'',
      personaId:document.getElementById('pr_persona').value,
      wakeWords:document.getElementById('pr_wake').value,
      adminIds:document.getElementById('pr_admin').value,
      contextRounds:parseInt(document.getElementById('pr_rounds').value),
      style:document.getElementById('pr_style').value,
      keywordReplies:keywords,
      welcome:document.getElementById('pr_welcome').value,
      groupOnlyAt:document.getElementById('pr_groupAt').checked,
      kbEnabled:document.getElementById('pr_kb').checked,
      voiceEnabled:document.getElementById('pr_voice').checked,
      imageEnabled:document.getElementById('pr_image').checked}});
    toast('配置已保存，立即生效');refresh();
  }catch(e){toast(e.message);}
}
async function newProfile(){
  const r=await api('/api/profiles/save',{profile:{name:'未命名配置'}});
  curProfile=r.id;toast('已新建配置文件');refresh();
}
async function copyProfile(){
  const p=S.config.profiles.find(x=>x.id===curProfile);
  const copy={...p,name:p.name+' 副本'};delete copy.id;
  const r=await api('/api/profiles/save',{profile:copy});
  curProfile=r.id;toast('已复制');refresh();
}
async function deleteProfile(){
  try{await api('/api/profiles/delete',{id:curProfile});curProfile=null;toast('已删除');refresh();}
  catch(e){toast(e.message);}
}
async function chatTest(){
  const out=document.getElementById('profileChatOut');
  out.style.display='';out.textContent='思考中…';
  try{const r=await api('/api/chat-test',{profileId:curProfile,text:'你好，介绍一下你自己'});
    out.textContent=r.reply;
  }catch(e){out.textContent='试聊失败：'+e.message;}
}

/* ---------- 人格 ---------- */
function renderPersonas(){
  const personas=S.config.personas;
  if(!curPersona||!personas.find(p=>p.id===curPersona))curPersona=personas[0].id;
  document.getElementById('personaList').innerHTML=personas.map(p=>`
    <button class="list-item ${p.id===curPersona?'active':''}" onclick="curPersona='${p.id}';renderPersonas()">
      <div class="avatar">${esc(p.name[0]||'助')}</div>
      <div style="min-width:0"><div style="font-weight:600">${esc(p.name)}</div>
      <div class="muted small" style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:190px">${esc(p.prompt||'')}</div></div>
    </button>`).join('');
  const p=personas.find(x=>x.id===curPersona);
  const usedBy=S.config.profiles.filter(x=>x.personaId===p.id).map(x=>x.name).join('、');
  document.getElementById('personaEditor').innerHTML=`
    <div class="row"><div class="avatar" style="width:46px;height:46px;font-size:18px">${esc(p.name[0]||'助')}</div>
      <div><h3>${esc(p.name)}</h3><div class="muted small">${usedBy?'被「'+esc(usedBy)+'」使用':'还没被配置文件使用'}</div></div>
      <span class="sp"></span>
      <button class="btn ghost sm" onclick="exportPersona()">导出</button>
      <button class="btn danger sm" onclick="deletePersona()">删除</button></div>
    <div style="height:16px"></div>
    <div class="field"><label>人格名称</label><input id="pe_name" value="${esc(p.name)}"></div>
    <div class="field"><label>系统提示词</label><textarea id="pe_prompt" rows="6">${esc(p.prompt||'')}</textarea>
      <div class="hint">这段话每次对话都会发给模型，决定它的身份和语气。</div></div>
    <div class="grid g2">
      <div class="field"><label>开场白（新会话第一句）</label><input id="pe_opening" value="${esc(p.opening||'')}"></div>
      <div class="field"><label>温度（越低越稳，越高越活泼）</label>
        <div class="row"><input type="range" id="pe_temp" min="0" max="100" value="${Math.round((p.temperature??0.7)*100)}"
          style="padding:0;border:none;background:none" oninput="this.nextElementSibling.textContent=(this.value/100).toFixed(1)">
        <b style="width:34px;text-align:right">${(p.temperature??0.7).toFixed(1)}</b></div></div>
    </div>
    <div class="field"><label>示例对话（可选，帮模型学语气）</label>
      <textarea id="pe_examples" rows="3">${esc(p.examples||'')}</textarea></div>
    <div class="row" style="justify-content:flex-end;gap:10px">
      <button class="btn ghost" onclick="personaChatTest()">试聊一句</button>
      <button class="btn" onclick="savePersona()">保存人格</button></div>
    <div class="chat-box" id="personaChatOut" style="margin-top:14px;display:none"></div>`;
}
async function savePersona(){
  try{
    await api('/api/personas/save',{persona:{id:curPersona,
      name:document.getElementById('pe_name').value.trim()||'未命名人格',
      prompt:document.getElementById('pe_prompt').value,
      opening:document.getElementById('pe_opening').value,
      temperature:document.getElementById('pe_temp').value/100,
      examples:document.getElementById('pe_examples').value}});
    toast('人格已保存，新会话立即生效');refresh();
  }catch(e){toast(e.message);}
}
async function newPersona(){
  const r=await api('/api/personas/save',{persona:{name:'未命名人格',prompt:'',temperature:0.7}});
  curPersona=r.id;toast('已新建人格，填好提示词保存即可');refresh();
}
async function deletePersona(){
  try{await api('/api/personas/delete',{id:curPersona});curPersona=null;toast('已删除');refresh();}
  catch(e){toast(e.message);}
}
function exportPersona(){
  const p=S.config.personas.find(x=>x.id===curPersona);
  downloadBlob(new Blob([JSON.stringify(p,null,1)],{type:'application/json'}),p.name+'.json');
  toast('人格已导出为 .json');
}
async function personaChatTest(){
  const out=document.getElementById('personaChatOut');
  out.style.display='';out.textContent='思考中…';
  try{const r=await api('/api/chat-test',{personaId:curPersona,text:'你好，介绍一下你自己'});
    out.textContent=r.reply;
  }catch(e){out.textContent='试聊失败：'+e.message;}
}

/* ---------- 知识库 ---------- */
function renderKbs(){
  document.getElementById('kbGrid').innerHTML=S.kbs.length?S.kbs.map((kb,i)=>`
    <div class="card bot-card"><div class="bot-head">
      <div class="plug-ico" style="background:${PLUG_COLORS[i%PLUG_COLORS.length]}">
        <svg viewBox="0 0 24 24" fill="none" stroke-width="1.9" stroke-linecap="round"><path d="M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2z"/><path d="M4 19a2 2 0 0 1 2-2h13"/></svg></div>
      <div><h3>${esc(kb.name)}</h3><div class="muted small">${kb.docs.length} 篇文档 · ${kb.chunks} 个片段</div></div></div>
      <div style="margin:12px 0">${kb.docs.map(d=>`<div class="kv"><span>${esc(d.name)}</span><b>${d.chunks} 片段</b></div>`).join('')||'<p class="muted small">还没有文档，点上传文件喂给它。</p>'}</div>
      <div class="bot-foot">
        <button class="btn ghost sm" onclick="kbUploadTarget='${kb.id}';document.getElementById('kbFile').click()">上传文件</button>
        <span class="sp"></span>
        <button class="btn danger sm" onclick="deleteKb('${kb.id}')">删除</button>
      </div></div>`).join('')
    :'<div class="card"><p class="muted">还没有知识库，点右上角新建，再上传文档。</p></div>';
}
async function newKb(){
  const name=prompt('知识库名字','我的知识库');if(!name)return;
  await api('/api/kb/save',{name});toast('已新建知识库');refresh();
}
async function deleteKb(id){
  if(!confirm('删除这个知识库？里面的文档片段会一起删掉。'))return;
  await api('/api/kb/delete',{id});toast('已删除');refresh();
}
async function uploadKbFile(input){
  const f=input.files[0];if(!f||!kbUploadTarget)return;
  toast('正在切分文档…');
  try{const r=await api('/api/kb/upload',{kbId:kbUploadTarget,name:f.name,
      dataBase64:await fileToBase64(f)});
    toast('已加入，切成 '+r.chunks+' 个片段');
  }catch(e){toast('上传失败：'+e.message);}
  input.value='';refresh();
}
async function kbTest(){
  const q=document.getElementById('kbQuery').value.trim();if(!q)return;
  const box=document.getElementById('kbResult');box.innerHTML='<p class="muted small">检索中…</p>';
  try{const r=await api('/api/kb/search',{query:q});
    box.innerHTML=r.results.length?r.results.map(h=>
      `<div class="card" style="margin-bottom:10px;padding:14px"><div class="row">
       <span class="tag">${esc(h.kb)}</span><span class="tag gray">${esc(h.doc)}</span>
       <span class="sp"></span><span class="muted small">相关度 ${h.score}</span></div>
       <p class="small" style="margin-top:9px;line-height:1.6">${esc(h.text.slice(0,300))}</p></div>`).join('')
      :'<p class="muted small">没捞到相关内容，换个问法或先上传文档。</p>';
  }catch(e){box.innerHTML='<p class="small" style="color:var(--red)">'+esc(e.message)+'</p>';}
}

/* ---------- 未来任务 ---------- */
function scheduleText(sch){
  if(!sch)return '';
  if(sch.type==='daily')return '每天 '+sch.time;
  if(sch.type==='weekly')return '每周'+'一二三四五六日'[sch.weekday||0]+' '+sch.time;
  if(sch.type==='interval')return '每 '+sch.intervalMin+' 分钟';
  if(sch.type==='once')return sch.onceAt;
  return sch.type;
}
function renderTasks(){
  document.getElementById('tasksTag').textContent=S.tasks.filter(t=>t.enabled).length+' 个启用中';
  document.getElementById('taskRows').innerHTML=S.tasks.length?S.tasks.map(t=>{
    const bot=S.config.bots.find(b=>b.id===(t.action||{}).botId);
    return `<tr><td><b>${esc(t.name)}</b><div class="muted small">${esc((t.action||{}).text||'')}</div></td>
      <td>${esc(scheduleText(t.schedule))}</td>
      <td>${bot?esc(bot.name):'未选机器人'}${(t.action||{}).target?' · '+esc(t.action.target):''}</td>
      <td>${esc(t.nextRun||'—')}</td>
      <td>${t.lastResult?esc(t.lastResult):'<span class="muted">还没跑过</span>'}</td>
      <td><label class="switch"><input type="checkbox" ${t.enabled?'checked':''} onchange="toggleTask('${t.id}',this.checked)"><i></i></label></td>
      <td style="white-space:nowrap"><button class="btn ghost sm" onclick="runTaskNow('${t.id}')">立即执行</button>
      <button class="btn ghost sm" onclick='openTaskModal(${JSON.stringify(t.id)})'>编辑</button>
      <button class="btn danger sm" onclick="deleteTask('${t.id}')">删除</button></td></tr>`;
  }).join(''):'<tr><td colspan="7" class="muted">还没有任务，点右上角新建，或用下面一句话建。</td></tr>';
}
function openTaskModal(id,preset){
  const t=id?S.tasks.find(x=>x.id===id):(preset||null);
  const sch=(t&&t.schedule)||{type:'daily',time:'08:00'};
  const act=(t&&t.action)||{type:'send',text:''};
  openModal(id?'编辑任务':'新建任务',`
    <div class="field"><label>任务名</label><input id="tf_name" value="${esc(t?t.name:'')}" placeholder="如 早安推送"></div>
    <div class="grid g2">
      <div class="field"><label>执行方式</label><select id="tf_type" onchange="taskTypeChange()">
        <option value="daily" ${sch.type==='daily'?'selected':''}>每天</option>
        <option value="weekly" ${sch.type==='weekly'?'selected':''}>每周</option>
        <option value="interval" ${sch.type==='interval'?'selected':''}>每隔一段时间</option>
        <option value="once" ${sch.type==='once'?'selected':''}>只执行一次</option></select></div>
      <div class="field" id="tf_timeWrap"><label>时间</label><input id="tf_time" type="time" value="${esc(sch.time||'08:00')}"></div>
      <div class="field" id="tf_weekWrap" style="display:none"><label>星期</label><select id="tf_weekday">
        ${'一二三四五六日'.split('').map((w,i)=>`<option value="${i}" ${sch.weekday===i?'selected':''}>周${w}</option>`).join('')}</select></div>
      <div class="field" id="tf_intervalWrap" style="display:none"><label>间隔（分钟）</label>
        <input id="tf_interval" type="number" value="${sch.intervalMin||60}"></div>
      <div class="field" id="tf_onceWrap" style="display:none"><label>日期时间</label>
        <input id="tf_once" type="datetime-local" value="${esc((sch.onceAt||'').replace(' ','T'))}"></div>
    </div>
    <div class="grid g2">
      <div class="field"><label>用哪个机器人发</label><select id="tf_bot">
        ${S.config.bots.map(b=>`<option value="${b.id}" ${act.botId===b.id?'selected':''}>${esc(b.name)}</option>`).join('')}</select></div>
      <div class="field"><label>发到哪里（群号/用户ID/频道ID）</label><input id="tf_target" value="${esc(act.target||'')}">
        <div class="hint">QQ 群填群号，私聊填 QQ 号；Discord/Telegram 填频道或会话 ID。</div></div>
    </div>
    <div class="kv"><span>发到群聊（QQ 个人号区分群/私聊）</span>
      <label class="switch"><input type="checkbox" id="tf_group" ${act.group?'checked':''}><i></i></label></div>
    <div class="field" style="margin-top:14px"><label>内容</label>
      <select id="tf_actionType" style="margin-bottom:8px">
        <option value="send" ${act.type==='send'?'selected':''}>直接发这段文字</option>
        <option value="ai" ${act.type==='ai'?'selected':''}>让模型生成（下面填提示词）</option></select>
      <textarea id="tf_text" rows="3" placeholder="如：早上好，今天也要加油">${esc(act.text||'')}</textarea></div>`,
    `<button class="btn ghost" onclick="closeModal()">取消</button>
     <button class="btn" onclick="saveTask('${id||''}')">保存任务</button>`);
  taskTypeChange();
}
function taskTypeChange(){
  const type=document.getElementById('tf_type').value;
  document.getElementById('tf_timeWrap').style.display=(type==='daily'||type==='weekly')?'':'none';
  document.getElementById('tf_weekWrap').style.display=type==='weekly'?'':'none';
  document.getElementById('tf_intervalWrap').style.display=type==='interval'?'':'none';
  document.getElementById('tf_onceWrap').style.display=type==='once'?'':'none';
}
async function saveTask(id){
  const type=document.getElementById('tf_type').value;
  const schedule={type,time:document.getElementById('tf_time').value||'08:00',
    weekday:parseInt(document.getElementById('tf_weekday').value),
    intervalMin:parseInt(document.getElementById('tf_interval').value||'60'),
    onceAt:(document.getElementById('tf_once').value||'').replace('T',' ')};
  try{
    await api('/api/tasks/save',{task:{id:id||undefined,
      name:document.getElementById('tf_name').value.trim()||'未命名任务',
      enabled:true,schedule,
      action:{type:document.getElementById('tf_actionType').value,
        botId:document.getElementById('tf_bot').value,
        target:document.getElementById('tf_target').value.trim(),
        group:document.getElementById('tf_group').checked,
        text:document.getElementById('tf_text').value}}});
    closeModal();toast('任务已保存');refresh();
  }catch(e){toast(e.message);}
}
async function toggleTask(id,on){
  const t=S.tasks.find(x=>x.id===id);
  await api('/api/tasks/save',{task:{...t,enabled:on}});
  toast(on?'任务已启用':'任务已停用');refresh();
}
async function deleteTask(id){
  if(!confirm('删除这个任务？'))return;
  await api('/api/tasks/delete',{id});toast('已删除');refresh();
}
async function runTaskNow(id){
  toast('正在执行…');
  try{const r=await api('/api/tasks/run-now',{id});toast('执行结果：'+r.result);}
  catch(e){toast(e.message);}
  refresh();
}
async function parseTaskSay(){
  const text=document.getElementById('taskSay').value.trim();if(!text)return;
  try{const r=await api('/api/tasks/parse',{text});
    openTaskModal(null,r.task);
    toast('已解析，请确认机器人和发送目标');
  }catch(e){toast(e.message);}
}

/* ---------- 数据与日志 ---------- */
function renderData(){
  const st=S.stats;
  document.getElementById('dataStats').innerHTML=
    statCard('累计消息',st.totalMessages,'今日 '+st.todayMessages+' 条')+
    statCard('累计模型调用',st.aiCalls,'成功率 '+st.aiOkRate+'%')+
    statCard('数据目录',fmtGB(st.dataSizeGB)+'<small> GB</small>','含知识库与插件')+
    statCard('日志文件',fmtGB(st.logSizeGB)+'<small> GB</small>','日志自动轮转');
  document.getElementById('usageDesc').textContent=
    '累计模型用量约 '+st.tokens.toLocaleString()+' tokens（各提供商价格不同，这里只统计量）。';
}
async function loadLogs(){
  const q=document.getElementById('logSearch').value;
  const level=document.getElementById('logLevel').value;
  try{
    const r=await api('/api/logs?q='+encodeURIComponent(q)+'&level='+level);
    const box=document.getElementById('logbox');
    const atBottom=box.scrollHeight-box.scrollTop-box.clientHeight<60;
    box.innerHTML=r.logs.map(l=>{
      const cls=l.level==='ERROR'?'err':l.level==='WARN'?'warn':'';
      return `<div><span class="tm">[${esc(l.time)}]</span> <span class="${cls}">[${l.level}] ${esc(l.text)}</span></div>`;
    }).join('')||'<div class="tm">没有符合条件的日志</div>';
    if(atBottom)box.scrollTop=box.scrollHeight;
  }catch(e){}
}
function downloadBlob(blob,name){
  const a=document.createElement('a');
  a.href=URL.createObjectURL(blob);a.download=name;a.click();
  setTimeout(()=>URL.revokeObjectURL(a.href),4000);
}
async function downloadRaw(path,fallbackName){
  const r=await fetch(path,{headers:{'X-Skybot':'1'}});
  if(!r.ok){toast('下载失败');return;}
  const disp=r.headers.get('Content-Disposition')||'';
  const m=disp.match(/filename\*=UTF-8''([^;]+)/);
  downloadBlob(await r.blob(),m?decodeURIComponent(m[1]):fallbackName);
}
function exportLogs(){downloadRaw('/api/logs/export','skybot-log.txt');toast('日志已导出');}
function downloadBackup(){downloadRaw('/api/backup','skybot-backup.zip');toast('备份已生成（里面含密钥，自己保管好）');}
async function restoreBackup(input){
  const f=input.files[0];if(!f)return;
  if(!confirm('从备份恢复会覆盖现在的配置，确定？')){input.value='';return;}
  try{await api('/api/restore',{dataBase64:await fileToBase64(f)});
    toast('备份已恢复');refresh();
  }catch(e){toast('恢复失败：'+e.message);}
  input.value='';
}
/* ---------- AstrBot 配置导入导出 ---------- */
let astrbotImportText='';
function exportAstrbot(){
  const withSecrets=document.getElementById('astrbotSecrets').checked;
  if(withSecrets&&!confirm('导出的文件将包含明文 API Key 和机器人 Token，谁拿到谁就能用。确定要包含密钥导出吗？'))return;
  downloadRaw('/api/astrbot/export?secrets='+(withSecrets?'1':'0'),'skybot-astrbot-config.json');
  toast(withSecrets?'已导出（含密钥，自己保管好）':'已导出（密钥已脱敏）');
}
async function previewAstrbotImport(input){
  const f=input.files[0];input.value='';if(!f)return;
  try{
    astrbotImportText=await f.text();
    const r=await api('/api/astrbot/import-preview',{text:astrbotImportText});
    const p=r.preview,c=p.counts;
    const list=(title,arr)=>arr.length?`<div class="kv"><span>${title} ${arr.length} 项</span><span style="text-align:right">${arr.map(esc).join('、')}</span></div>`:'';
    openModal('导入预览：'+f.name,
      `<p class="muted small" style="margin-bottom:12px">将导入提供商 ${c.providers} 个、人格 ${c.personas} 个、配置文件 ${c.profiles} 个、机器人 ${c.bots} 个。同名自动改名，不覆盖现有配置。</p>`
      +list('模型提供商',p.providers)+list('人格',p.personas)
      +list('配置文件',p.profiles)+list('机器人（先禁用）',p.bots)
      +(p.renames.length?`<p class="small" style="margin-top:10px">改名：${p.renames.map(esc).join('；')}</p>`:'')
      +(p.warnings.length?`<p class="small" style="margin-top:10px;color:var(--red)">${p.warnings.map(esc).join('<br>')}</p>`:'')
      +(p.secretsPresent?'<p class="small" style="margin-top:10px">文件里带密钥，将一并导入到本机配置。</p>':''),
      '<button class="btn ghost" onclick="closeModal()">取消</button>'
      +'<button class="btn" onclick="doAstrbotImport()">确认导入</button>');
  }catch(e){toast('导入预览失败：'+e.message);}
}
async function doAstrbotImport(){
  try{
    const r=await api('/api/astrbot/import',{text:astrbotImportText});
    const c=r.summary.counts;
    closeModal();astrbotImportText='';
    toast(`导入完成：提供商 ${c.providers}、人格 ${c.personas}、配置文件 ${c.profiles}、机器人 ${c.bots}（机器人先禁用）`);
    refresh();
  }catch(e){toast('导入失败：'+e.message);}
}
async function cleanup(){
  const r=await api('/api/cleanup',{});
  toast('已清理 '+fmtGB(r.freedGB)+' GB 缓存');refresh();
}

/* ---------- 设置 ---------- */
const ACCENTS=[['浅蓝','#2f8cff'],['青绿','#17b8a6'],['紫','#7c6cf0'],['粉','#f06ba8'],['橙','#f5a623']];
function renderSettings(){
  const s=S.config.settings,st=S.stats;
  if(document.activeElement.id.startsWith('set'))return; // 正在输入别覆盖
  document.getElementById('darkSwitch').checked=document.documentElement.dataset.theme==='dark';
  document.getElementById('fontSizeSel').value=s.fontSize||'standard';
  document.getElementById('setPort').value=s.port;
  document.getElementById('setLan').value=s.lan?'1':'0';
  document.getElementById('setProxy').value=s.proxy||'';
  document.getElementById('setMarketUrl').value=s.marketUrl||'';
  document.getElementById('setAutostart').checked=!!s.autostart;
  document.getElementById('setOpenBrowser').checked=s.openBrowser!==false;
  document.getElementById('setAutoUpdate').checked=s.autoCheckUpdate!==false;
  document.getElementById('adminPwHint').textContent=s.hasAdminPassword
    ?'已设管理员密码，填新密码可更换。':'还没设密码；开局域网前请先设密码。';
  document.getElementById('accentRow').innerHTML=ACCENTS.map(([name,color])=>
    `<button title="${name}" onclick="setAccent('${color}')" style="width:24px;height:24px;border-radius:50%;background:${color};border:2px solid #fff;${s.accent===color?'box-shadow:0 0 0 2px '+color:''}"></button>`).join('');
  document.getElementById('envInfo').innerHTML=`
    <div class="kv"><span>SkyBOT 版本</span><b>Linux / Termux 版 v${S.version}</b></div>
    <div class="kv"><span>Python 环境</span><b>系统 ${st.pythonVersion} · 已就绪</b></div>
    <div class="kv"><span>内存</span><b>已用 ${fmtGB(st.memoryUsedGB)} / ${fmtGB(st.memoryTotalGB)} GB（可用 ${fmtGB(st.memoryFreeGB)} GB）</b></div>
    <div class="kv"><span>存储</span><b>已用 ${fmtGB(st.diskUsedGB)} / ${fmtGB(st.diskTotalGB)} GB（剩余 ${fmtGB(st.diskFreeGB)} GB）</b></div>
    <div class="kv"><span>数据目录大小</span><b>${fmtGB(st.dataSizeGB)} GB</b></div>
    <div class="kv"><span>日志文件大小</span><b>${fmtGB(st.logSizeGB)} GB</b></div>
    <div class="kv"><span>数据目录</span><code class="inline" style="word-break:break-all">${esc(st.dataDir)}</code></div>
    <div class="kv"><span>插件目录</span><code class="inline">skybot-data/plugins</code></div>
    <div class="kv"><span>pip 库目录</span><code class="inline">skybot-data/pylibs</code></div>`;
}
function setAccent(color){S.config.settings.accent=color;applyAccent(color);saveSettings(true);renderSettings();}
async function saveSettings(silent){
  const s=S.config.settings;
  const payload={theme:s.theme,accent:s.accent,
    fontSize:document.getElementById('fontSizeSel').value,
    port:parseInt(document.getElementById('setPort').value||'7493'),
    lan:document.getElementById('setLan').value==='1',
    proxy:document.getElementById('setProxy').value.trim(),
    marketUrl:document.getElementById('setMarketUrl').value.trim(),
    autostart:document.getElementById('setAutostart').checked,
    openBrowser:document.getElementById('setOpenBrowser').checked,
    autoCheckUpdate:document.getElementById('setAutoUpdate').checked};
  const pw=document.getElementById('setAdminPw').value;
  if(pw)payload.adminPassword=pw;
  if(payload.lan&&!s.hasAdminPassword&&!pw){
    toast('开局域网访问前请先设管理员密码');return;
  }
  try{const r=await api('/api/settings/save',{settings:payload});
    document.getElementById('setAdminPw').value='';
    if(!silent)toast('设置已保存。'+(r.note||''));
    refresh();
  }catch(e){toast(e.message);}
}
async function selfCheck(){
  const out=document.getElementById('selfCheckOut');
  out.innerHTML='<p class="muted small">自检中…</p>';
  try{const r=await api('/api/settings/selfcheck');
    out.innerHTML=r.checks.map(c=>
      `<div class="kv"><span>${esc(c.name)}</span><b style="color:${c.ok?'var(--green)':'var(--red)'}">${c.ok?'正常':'异常'}</b></div>`).join('');
  }catch(e){out.innerHTML='<p class="small" style="color:var(--red)">'+esc(e.message)+'</p>';}
}
let updatePollTimer=null;
async function checkUpdate(){
  const desc=document.getElementById('updateDesc');
  const btn=document.getElementById('downloadUpdateBtn');
  desc.textContent='正在检查…';btn.style.display='none';
  try{const r=await api('/api/settings/check-update');
    if(!r.hasUpdate){desc.textContent='当前已是最新版本（v'+r.current+'）。';return;}
    if(r.asset){
      desc.textContent='有新版本 '+r.latest+'：'+r.asset.name+(r.asset.sizeMB?'（'+r.asset.sizeMB+' MB）':'')+'。点下面按钮直接下载、安装并自动重启，不用跳浏览器。';
      btn.style.display='';
    }else{
      desc.textContent='有新版本 '+r.latest+'，但发布页里还没有 Linux 包（skybot-linux-*.tar.gz），等发布后再来下载。';
    }
  }catch(e){desc.textContent=e.message;}
}
async function downloadUpdate(){
  const btn=document.getElementById('downloadUpdateBtn');
  btn.disabled=true;
  try{await api('/api/settings/download-update',{});}
  catch(e){document.getElementById('updateDesc').textContent=e.message;btn.disabled=false;return;}
  document.getElementById('updateProgress').style.display='';
  clearInterval(updatePollTimer);
  updatePollTimer=setInterval(pollUpdateStatus,500);
  pollUpdateStatus();
}
async function pollUpdateStatus(){
  let u;
  try{u=(await api('/api/settings/update-status')).update;}catch(e){return;}
  const bar=document.getElementById('updateBar');
  const txt=document.getElementById('updateProgressText');
  document.getElementById('updateProgress').style.display='';
  bar.style.width=(u.percent||0)+'%';
  const mb=n=>(n/1024/1024).toFixed(2);
  if(u.status==='downloading'){
    txt.textContent='正在下载 '+u.file+'：'+mb(u.downloaded)+' / '+mb(u.total)+' MB（'+(u.percent||0)+'% · '+u.speedMBps+' MB/s）';
  }else if(u.status==='installing'){
    txt.textContent=u.message||'正在直接安装新版…';
  }else if(u.status==='restarting'){
    txt.textContent=u.message||'新版已安装，正在自动重启…';
    clearInterval(updatePollTimer);
    let tries=0;const wait=setInterval(async()=>{tries++;
      try{const r=await fetch('/api/ping');if(r.ok){clearInterval(wait);location.reload();}}catch(e){}
      if(tries>40){clearInterval(wait);txt.textContent='重启时间有点久，手动刷新页面看看；没起来就在终端重新运行 skybot。';}
    },1000);
  }else if(u.status==='done'){
    clearInterval(updatePollTimer);
    document.getElementById('downloadUpdateBtn').disabled=false;
    txt.textContent=u.message||'更新完成。';toast('更新完成');
  }else if(u.status==='error'){
    clearInterval(updatePollTimer);
    document.getElementById('downloadUpdateBtn').disabled=false;
    txt.textContent=u.message||'下载失败，请重试。';
  }
}
async function openDataFolder(){
  try{const r=await api('/api/settings/open-folder',{});
    toast(r.opened?'已打开数据文件夹':(r.note||('数据目录：'+r.path)));
  }catch(e){toast(e.message);}
}
async function resetAll(){
  if(!confirm('重置会清空全部配置与数据（会先自动备份）。确定重置？'))return;
  if(!confirm('再确认一次：机器人、提供商、人格、知识库都会恢复默认。'))return;
  await api('/api/reset',{});toast('已重置');refresh();
}
async function quitApp(){
  if(!confirm('退出 SkyBOT 并停止全部机器人？'))return;
  try{await api('/api/quit',{});}catch(e){}
  document.body.innerHTML='<div style="display:grid;place-items:center;height:100vh;font-family:sans-serif"><div style="text-align:center"><h2>SkyBOT 已退出</h2><p style="color:#6b87a3">可以关闭这个窗口了。终端里重新运行 skybot 即可再启动。</p></div></div>';
}


/* ---------- 右上角选项菜单（照 AstrBot） ---------- */
/* ---------- 四语言：简体 / 繁體 / 日本語 / English ----------
   静态文案走 DOM 文本节点翻译（原文缓存），动态文案走 t_()（toast/弹窗标题/
   页标题/confirm）+ MutationObserver 兜底渲染出的节点。用户数据（名字、
   描述、日志、聊天回复）不译：只命中字典里的界面词/句，日志与聊天区跳过。 */
const TR={
'总览':['Overview','概要'],'机器人':['Bots','ボット'],'模型提供商':['Providers','モデル提供元'],
'插件':['Plugins','プラグイン'],'配置文件':['Profiles','設定ファイル'],'数据与日志':['Data & Logs','データとログ'],
'人格设定':['Persona','人格設定'],'知识库':['Knowledge','ナレッジベース'],'未来任务':['Tasks','未来タスク'],
'系统设置':['Settings','システム設定'],'系统':['System','システム'],'扩展功能':['Extensions','拡張機能'],
'选项':['Options','オプション'],'检查更新':['Check for updates','更新を確認'],'语言':['Language','言語'],
'主题':['Theme','テーマ'],'浅色':['Light','ライト'],'深色':['Dark','ダーク'],'跟随系统':['System','システムに従う'],
'修改密码':['Change password','パスワード変更'],'退出':['Quit','終了'],'菜单':['Menu','メニュー'],
'切换深色 / 浅色':['Toggle dark / light','ダーク/ライト切替'],'电脑版':['Desktop','デスクトップ版'],
'一眼看清机器人现在跑得怎么样':['See how your bots are doing at a glance','ボットの状態を一目で確認'],
'微信 / QQ / Discord / Telegram / Matrix 全部在这里管':['Manage WeChat / QQ / Discord / Telegram / Matrix here','WeChat / QQ / Discord / Telegram / Matrix をここで管理'],
'Key 只填在这里，配置文件里只选模型':['Keys live only here; profiles just pick a model','キーはここだけ。設定ファイルではモデルを選ぶだけ'],
'Python 插件，装好启用即可':['Python plugins — install and enable','Python プラグイン、入れて有効化するだけ'],
'一套配置 = 模型 + 人格 + 唤醒规则':['A profile = model + persona + wake rules','設定 = モデル + 人格 + 起動ルール'],
'决定机器人说话的样子':['How the bot talks','ボットの話し方を決める'],
'把文档喂给机器人，回答时先查这里':['Feed documents; the bot checks here first','ドキュメントを渡すと回答前にここを検索'],
'到点自动发消息或让模型生成':['Send or generate messages on schedule','時刻になったら送信・生成'],
'运行日志、备份、用量都在这里':['Logs, backups and usage','ログ、バックアップ、使用量'],
'外观、控制台、运行环境':['Appearance, console, runtime','外観、コンソール、実行環境'],
'你好':['Hello','こんにちは'],'终端启动后全部机器人自动连接，网页只看状态和配置':['Bots auto-connect on start; this page is for status and config','起動時に全ボットが自動接続。ここでは状態と設定のみ'],
'正在启动':['Starting','起動中'],'全部机器人自动连接中':['Connecting all bots','全ボット接続中'],
'近 7 天消息量':['Messages, last 7 days','直近7日のメッセージ数'],'全部平台':['All platforms','全プラットフォーム'],
'平台连接状态':['Platform connections','プラットフォーム接続状態'],'去管理':['Manage','管理へ'],
'最近消息':['Recent messages','最近のメッセージ'],'实时':['Live','リアルタイム'],'快捷操作':['Quick actions','クイック操作'],
'＋ 配置机器人（微信扫码 / QQ / Discord…）':['+ Set up a bot (WeChat QR / QQ / Discord…)','＋ ボット設定（WeChat QR / QQ / Discord…）'],
'＋ 安装 Python 插件':['+ Install a Python plugin','＋ Python プラグインを入れる'],
'＋ 新建未来任务':['+ New task','＋ 未来タスクを作成'],'⇩ 一键备份全部数据':['⇩ Back up everything','⇩ 全データをバックアップ'],
'试聊（走完整管线：指令 → 插件 → AI，不发到平台）':['Try chat (full pipeline: command → plugin → AI, not sent to platforms)','試しチャット（コマンド → プラグイン → AI、プラットフォームには送らない）'],
'发送':['Send','送信'],'回复会显示在这里。':['Replies appear here.','返信はここに表示されます。'],
'搜索页面、插件、机器人…':['Search pages, plugins, bots…','ページ・プラグイン・ボットを検索…'],
'如：/hello、你好、帮我写一首诗':['e.g. /hello, hi, write me a poem','例：/hello、こんにちは、詩を書いて'],
'个在线':['online','台オンライン'],'＋ 新增机器人':['+ Add bot','＋ ボット追加'],'新增机器人':['Add bot','ボット追加'],
'每个平台可建多个机器人，点「配置」填连接信息；开关控制启停，改完保存自动重连。密钥只存本机。':['Multiple bots per platform. Use Configure for connection details; the switch starts/stops. Saving reconnects automatically. Secrets stay on this machine.','プラットフォームごとに複数作成可。「設定」で接続情報を入力、スイッチで起動/停止。保存で自動再接続。秘密はこの端末のみ。'],
'＋ 新增提供商':['+ Add provider','＋ 提供元追加'],'新增提供商':['Add provider','提供元追加'],
'API Key 只填在这里。配置文件里只选已配好的模型，不重复填 Key。':['API keys live only here. Profiles just pick a configured model.','API キーはここだけ。設定ファイルでは設定済みモデルを選ぶだけ。'],
'对话模型':['Chat models','対話モデル'],'向量 / 重排':['Embedding / rerank','埋め込み / リランク'],
'语音与生图':['Voice & image','音声と画像生成'],'可用模型':['Available models','利用可能なモデル'],
'所属提供商':['Provider','提供元'],'类型':['Type','種類'],'状态':['Status','状態'],
'Python 插件':['Python plugin','Python プラグイン'],'从文件安装':['Install from file','ファイルから入れる'],
'＋ 填链接导入':['+ Import from link','＋ リンクから取り込む'],'填链接导入插件':['Import plugin from link','リンクからプラグインを取り込む'],
'插件市场可切换 SkyBOT 市场（GitHub topic：skybot-plugin）和 AstrBot 官方市场；也可填 GitHub 仓库或 zip 链接导入，或从文件安装 SkyBOT（plugin.json）/ AstrBot（metadata.yaml）插件 zip。插件等于在本机运行代码，只装信任来源。':['Switch between the SkyBOT market (GitHub topic: skybot-plugin) and the official AstrBot market, import a GitHub repo / zip link, or install a SkyBOT (plugin.json) / AstrBot (metadata.yaml) zip from file. Plugins run code on this machine — only install trusted sources.','SkyBOT マーケット（GitHub topic: skybot-plugin）と AstrBot 公式マーケットを切替可。GitHub リポジトリ / zip リンク、または SkyBOT（plugin.json）/ AstrBot（metadata.yaml）zip ファイルからも入れられます。プラグインはこの端末でコードを実行します。信頼できるものだけ入れてください。'],
'已安装':['Installed','インストール済み'],'插件市场':['Plugin market','プラグインマーケット'],
'pip 库管理':['pip packages','pip ライブラリ管理'],'SkyBOT 市场':['SkyBOT market','SkyBOT マーケット'],
'AstrBot 市场':['AstrBot market','AstrBot マーケット'],'搜索':['Search','検索'],
'搜索插件名 / 作者 / 简介':['Search name / author / description','名前 / 作者 / 説明を検索'],
'插件依赖的 Python 库装进 skybot-data/pylibs，不污染系统。':['Plugin Python libraries go into skybot-data/pylibs, keeping the system clean.','プラグインの Python ライブラリは skybot-data/pylibs に入り、システムを汚しません。'],
'清华镜像（快）':['Tsinghua mirror (fast)','清華ミラー（高速）'],'PyPI 官方':['PyPI official','PyPI 公式'],
'阿里云镜像':['Aliyun mirror','Aliyun ミラー'],'pip 安装':['pip install','pip インストール'],
'常用：':['Common: ','よく使う：'],'库名':['Package','ライブラリ名'],'版本':['Version','バージョン'],'大小':['Size','サイズ'],
'＋ 新建配置':['+ New profile','＋ 設定を作成'],'新建配置':['New profile','設定を作成'],
'一套配置 = 用哪个模型 + 哪个人格 + 唤醒规则。不同机器人可以绑不同配置（机器人页里选）。':['A profile = model + persona + wake rules. Different bots can bind different profiles (pick on the Bots page).','設定 = モデル + 人格 + 起動ルール。ボットごとに違う設定を紐付け可（ボットページで選択）。'],
'＋ 新建人格':['+ New persona','＋ 人格を作成'],'新建人格':['New persona','人格を作成'],
'决定机器人说话的样子：它是谁、怎么说话、什么不能说。':['How the bot talks: who it is, its style, and what it must not say.','ボットの話し方：何者か、口調、言ってはいけないこと。'],
'＋ 新建知识库':['+ New knowledge base','＋ ナレッジベースを作成'],'新建知识库':['New knowledge base','ナレッジベースを作成'],
'把文档（txt/md/csv/json/docx）喂给机器人，回答时会先查这里。配了向量模型就用向量检索，没配用关键词检索。':['Feed documents (txt/md/csv/json/docx); the bot searches here before answering. Vector search if an embedding model is set, otherwise keyword search.','ドキュメント（txt/md/csv/json/docx）を渡すと回答前に検索します。埋め込みモデルがあればベクトル検索、なければキーワード検索。'],
'检索测试':['Retrieval test','検索テスト'],'输入一句话，看看机器人会从知识库里捞出什么。':['Type a sentence to see what the bot would retrieve.','一文入力して、ナレッジから何が取れるか確認。'],
'如：退款要走什么流程？':['e.g. What is the refund process?','例：返金の手続きは？'],'测试检索':['Test retrieval','検索をテスト'],
'到点自动执行：发消息，或让模型生成一段话再发出去。SkyBOT 进程运行期间自动执行。':['Runs on schedule: send a message, or let the model generate one. Runs while SkyBOT is up.','時刻に自動実行：メッセージ送信、またはモデル生成して送信。SkyBOT 起動中のみ。'],
'个启用中':['enabled','件有効'],'＋ 新建任务':['+ New task','＋ タスクを作成'],'新建任务':['New task','タスクを作成'],
'编辑任务':['Edit task','タスク編集'],'任务':['Task','タスク'],'执行时间':['Schedule','実行時刻'],
'发到哪里':['Send to','送信先'],'下次执行':['Next run','次回実行'],'上次结果':['Last result','前回結果'],
'启用':['Enabled','有効'],'一句话建任务':['Create a task in one sentence','一文でタスク作成'],
'用大白话说，SkyBOT 自动拆成时间 + 内容，确认后再保存。':['Say it plainly; SkyBOT splits time + content for you to confirm.','普通の言葉で書けば、時刻 + 内容に自動分解して確認後に保存。'],
'如：每周五下午五点发周报提醒':['e.g. Every Friday 5pm send a weekly-report reminder','例：毎週金曜17時に週報リマインドを送る'],
'解析':['Parse','解析'],'运行日志':['Logs','実行ログ'],'实时滚动':['Live tail','リアルタイム'],
'过滤日志…':['Filter logs…','ログを絞り込む…'],'全部级别':['All levels','全レベル'],
'导出':['Export','エクスポート'],'清屏':['Clear','クリア'],
'与 AstrBot 互通配置（导入 / 导出）':['AstrBot config interop (import / export)','AstrBot 設定の相互運用（取り込み / 書き出し）'],
'把 SkyBOT 的配置文件、人格、模型提供商、机器人导出成 AstrBot 能用的':['Export SkyBOT profiles, personas, providers and bots as AstrBot-compatible','SkyBOT の設定ファイル・人格・提供元・ボットを AstrBot 互換の'],
'格式；也可以把 AstrBot 的':['format; or import AstrBot','形式で書き出し。AstrBot の'],
'（或单个配置文件）导进来，':['(or a single profile) —','（または単一設定ファイル）も取り込めます。'],
'自动对应提供商 / 人格 / 机器人。同名会自动改名，不会覆盖现有的；':['providers / personas / bots are matched automatically. Name clashes are renamed, never overwritten;','提供元 / 人格 / ボットは自動対応。同名は自動リネームで上書きしません。'],
'导入的机器人先保持禁用，确认后再手动启用。':['imported bots start disabled; enable them manually after checking.','取り込んだボットは最初無効。確認後に手動で有効化してください。'],
'导出 AstrBot 配置 JSON':['Export AstrBot config JSON','AstrBot 設定 JSON を書き出す'],
'导入 AstrBot 配置…':['Import AstrBot config…','AstrBot 設定を取り込む…'],
'导出时包含真实密钥（API Key / Token）':['Include real secrets in export (API Key / Token)','書き出しに本物の秘密を含める（API Key / Token）'],
'备份与恢复':['Backup & restore','バックアップと復元'],
'配置、人格、知识库、插件打包成一个文件，换电脑导入即恢复。备份里含密钥，自己保管好。':['Profiles, personas, knowledge and plugins in one file; import on another machine to restore. Backups contain secrets — keep them safe.','設定・人格・ナレッジ・プラグインを1ファイルに。別端末で取り込めば復元。秘密を含むので保管に注意。'],
'立即备份':['Back up now','今すぐバックアップ'],'从备份恢复':['Restore from backup','バックアップから復元'],
'数据清理':['Data cleanup','データ整理'],'清理 Python 缓存和旧日志。':['Clean Python caches and old logs.','Python キャッシュと古いログを整理。'],
'一键清理缓存':['Clean caches','キャッシュを整理'],'用量统计':['Usage','使用量'],'看提供商':['View providers','提供元を見る'],
'外观':['Appearance','外観'],'深色模式':['Dark mode','ダークモード'],'主题色':['Accent color','テーマカラー'],
'界面字号':['Font size','文字サイズ'],'标准':['Standard','標準'],'大一点':['Larger','大きめ'],'小一点':['Smaller','小さめ'],
'控制台':['Console','コンソール'],'控制台端口':['Console port','コンソールポート'],'访问范围':['Access scope','アクセス範囲'],
'仅本机':['This machine only','この端末のみ'],'局域网可访问':['LAN accessible','LAN からアクセス可'],
'管理员密码（局域网访问时必填）':['Admin password (required for LAN access)','管理者パスワード（LAN アクセス時に必須）'],
'留空不改':['Leave blank to keep','空欄なら変更なし'],'仅本机可不设；开局域网前请先设密码。':['Optional for local-only; set one before enabling LAN access.','この端末のみなら不要。LAN を開く前に設定してください。'],
'网络代理（Telegram/Discord 连不上时填）':['Network proxy (if Telegram/Discord cannot connect)','ネットワークプロキシ（Telegram/Discord が繋がらない時）'],
'如 http://127.0.0.1:7890，留空直连':['e.g. http://127.0.0.1:7890, blank = direct','例：http://127.0.0.1:7890、空欄で直接接続'],
'AstrBot 市场索引 URL（留空用官方源）':['AstrBot market index URL (blank = official)','AstrBot マーケット索引 URL（空欄で公式）'],
'插件市场可切换 SkyBOT 市场（GitHub topic：skybot-plugin）和 AstrBot 官方市场。官方索引打不开时，这里可换成镜像或自己的索引 JSON 地址。':['The market can switch between SkyBOT (GitHub topic: skybot-plugin) and official AstrBot. If the official index is unreachable, point this at a mirror or your own index JSON.','マーケットは SkyBOT（GitHub topic: skybot-plugin）と AstrBot 公式を切替可。公式索引が開けない時はミラーや自前の索引 JSON を指定。'],
'开机自动启动':['Start on boot','起動時に自動開始'],'启动时自动打开控制台窗口':['Open console window on start','起動時にコンソールを開く'],
'启动时自动打开控制台（默认关，只在终端打印地址；Termux 需 Termux:API）':['Open console on start (off by default; address printed in terminal; Termux needs Termux:API)','起動時にコンソールを開く（既定オフ、アドレスは端末に表示。Termux は Termux:API が必要）'],
'开机自动启动（Linux 写 systemd 用户服务；Termux 需 Termux:Boot，见 README）':['Start on boot (Linux: systemd user service; Termux: needs Termux:Boot, see README)','起動時に自動開始（Linux は systemd ユーザーサービス、Termux は Termux:Boot が必要。README 参照）'],
'保存设置':['Save settings','設定を保存'],'运行环境':['Runtime','実行環境'],
'打开数据文件夹':['Open data folder','データフォルダを開く'],'已打开数据文件夹':['Data folder opened','データフォルダを開きました'],
'环境自检':['Self check','環境セルフチェック'],'AstrBot 配置导入 / 导出':['AstrBot config import / export','AstrBot 設定の取り込み / 書き出し'],
'和 AstrBot 互通配置文件、人格、模型提供商、机器人，入口在「数据与日志」页。':['Exchange profiles, personas, providers and bots with AstrBot — see the Data & Logs page.','AstrBot と設定ファイル・人格・提供元・ボットを相互運用。入口は「データとログ」ページ。'],
'去导入 / 导出':['Go to import / export','取り込み / 書き出しへ'],'更新':['Updates','更新'],
'检查 GitHub 上有没有新版本，有的话直接在这里下载 Windows 包，不用跳浏览器。':['Check GitHub for a new version and download the Windows package right here.','GitHub の新バージョンを確認し、Windows パッケージをここで直接ダウンロード。'],
'检查 GitHub 上有没有新版本，有的话直接在这里下载 Linux 包，不用跳浏览器。':['Check GitHub for a new version and download the Linux package right here.','GitHub の新バージョンを確認し、Linux パッケージをここで直接ダウンロード。'],
'自动检查更新':['Auto-check updates','更新を自動確認'],'应用内下载更新':['Download update in app','アプリ内で更新をダウンロード'],
'危险区':['Danger zone','危険ゾーン'],
'重置会清空全部配置与数据（会先自动备份一份到 backups 文件夹）。':['Reset wipes all config and data (an automatic backup is saved to backups/ first).','リセットで全設定とデータを消去（先に backups/ へ自動バックアップ）。'],
'重置全部数据':['Reset all data','全データをリセット'],'退出并停止全部机器人':['Quit and stop all bots','終了して全ボット停止'],
'配置':['Configure','設定'],'取消':['Cancel','キャンセル'],'保存':['Save','保存'],'删除':['Delete','削除'],
'已删除':['Deleted','削除しました'],'关闭':['Close','閉じる'],'安装':['Install','インストール'],
'卸载':['Uninstall','アンインストール'],'已卸载':['Uninstalled','アンインストールしました'],
'已启用':['Enabled','有効化しました'],'已停用':['Disabled','無効化しました'],'未启用':['Disabled','無効'],
'已保存':['Saved','保存しました'],'未知作者':['Unknown author','作者不明'],'依赖':['needs','依存'],
'AstrBot 插件':['AstrBot plugin','AstrBot プラグイン'],'SkyBOT 插件':['SkyBOT plugin','SkyBOT プラグイン'],
'扩展面板':['Extension panel','拡張パネル'],'面板页面':['Panel page','パネルページ'],
'还没有插件：去插件市场（SkyBOT / AstrBot）装，或填链接导入。':['No plugins yet: install from the market (SkyBOT / AstrBot) or import a link.','プラグインはまだありません。マーケット（SkyBOT / AstrBot）から入れるか、リンクで取り込んでください。'],
'正在加载 AstrBot 官方插件市场…':['Loading the official AstrBot market…','AstrBot 公式マーケットを読み込み中…'],
'正在加载 SkyBOT 市场（GitHub topic：skybot-plugin）…':['Loading the SkyBOT market (GitHub topic: skybot-plugin)…','SkyBOT マーケットを読み込み中（GitHub topic: skybot-plugin）…'],
'没搜到匹配的插件，换个关键词试试。':['No matching plugins. Try another keyword.','一致するプラグインがありません。別のキーワードで。'],
'AstrBot 市场暂时没有插件条目。':['The AstrBot market has no entries right now.','AstrBot マーケットに現在項目がありません。'],
'市场里暂时没有 SkyBOT 插件（GitHub 上带 skybot-plugin topic 的仓库会出现在这里）':['No SkyBOT plugins yet (GitHub repos tagged skybot-plugin will appear here)','SkyBOT プラグインはまだありません（skybot-plugin topic の GitHub リポジトリがここに出ます）'],
'市场加载失败：':['Market failed to load: ','マーケット読み込み失敗：'],
'这个插件没给仓库或下载地址':['This plugin has no repo or download URL','このプラグインにはリポジトリ/ダウンロード先がありません'],
'正在安装…':['Installing…','インストール中…'],'安装失败：':['Install failed: ','インストール失敗：'],
'正在安装插件…':['Installing plugin…','プラグインをインストール中…'],'正在下载插件…':['Downloading plugin…','プラグインをダウンロード中…'],
'导入失败：':['Import failed: ','取り込み失敗：'],'插件已启用':['Plugin enabled','プラグインを有効化しました'],
'插件已停用':['Plugin disabled','プラグインを無効化しました'],'插件配置已保存，运行中的插件已同步':['Plugin config saved and synced to the running plugin','プラグイン設定を保存し、実行中プラグインへ同期しました'],
'保存失败：':['Save failed: ','保存失敗：'],'读插件配置失败：':['Failed to read plugin config: ','プラグイン設定の読み込み失敗：'],
'保存配置':['Save config','設定を保存'],'配置 JSON 格式不对：':['Invalid config JSON: ','設定 JSON の形式が不正：'],
'还没装过库':['No packages installed yet','まだライブラリがありません'],
'输入库名，如 requests、pillow、httpx==0.27':['Package name, e.g. requests, pillow, httpx==0.27','ライブラリ名、例：requests、pillow、httpx==0.27'],
'插件依赖的 Python 库装进 skybot-data/pylibs，不污染系统。Windows 版可以装带编译的库（如 pillow）。':['Plugin libraries go into skybot-data/pylibs. The Windows build can install compiled wheels (e.g. pillow).','プラグインのライブラリは skybot-data/pylibs へ。Windows 版はコンパイル済みホイール（pillow 等）も可。'],
'插件依赖的 Python 库装进 skybot-data/pylibs，不污染系统。Linux 上带编译的库（如 pillow）要有对应平台的轮子，Termux 上很多装不上，优先用纯 Python 库。':['Plugin libraries go into skybot-data/pylibs. Compiled wheels (e.g. pillow) need a matching platform wheel on Linux; many will not install on Termux — prefer pure-Python packages.','プラグインのライブラリは skybot-data/pylibs へ。Linux ではコンパイル済みホイール（pillow 等）に対応プラットフォーム用が必要で、Termux では多くが入りません。純 Python ライブラリ優先。'],
'微信':['WeChat','WeChat'],'个人号':['personal','個人'],'官方':['official','公式'],
'在线':['Online','オンライン'],'待连接':['Waiting','接続待ち'],'已运行':['Uptime','稼働時間'],
'内存':['Memory','メモリ'],'存储':['Storage','ストレージ'],'分钟':['min','分'],'成功率':['Success rate','成功率'],
'数据目录':['Data folder','データフォルダ'],'插件目录':['Plugin folder','プラグインフォルダ'],
'思考中…':['Thinking…','考え中…'],'试聊失败：':['Try-chat failed: ','試しチャット失敗：'],
'正在试聊…':['Trying chat…','試しチャット中…'],'没找到这个页面，试试搜「机器人」「插件」「日志」':['Page not found — try searching bots, plugins or logs','ページが見つかりません。「ボット」「プラグイン」「ログ」で検索を'],
'请求失败':['Request failed','リクエスト失敗'],'有新版本':['New version available','新バージョンがあります'],
'已是最新版本':['Already up to date','最新版です'],'检查更新失败':['Update check failed','更新確認に失敗'],
'设置控制台管理员密码（局域网访问时要用）。':['Set the console admin password (required for LAN access).','コンソール管理者パスワードを設定（LAN アクセス時に必要）。'],
'新密码':['New password','新しいパスワード'],'再输一次':['Confirm password','もう一度入力'],
'先填新密码':['Enter a password','パスワードを入力してください'],'两次密码不一致':['Passwords do not match','パスワードが一致しません'],
'密码已修改':['Password updated','パスワードを変更しました'],
'退出 SkyBOT 并停止全部机器人？':['Quit SkyBOT and stop all bots?','SkyBOT を終了して全ボットを止めますか？'],
'SkyBOT 已退出':['SkyBOT has quit','SkyBOT は終了しました'],
'可以关闭这个窗口了。重新双击 exe 即可再启动。':['You can close this window. Double-click the exe to start again.','このウィンドウを閉じて大丈夫です。exe をダブルクリックで再起動。'],
'可以关闭这个窗口了。终端里重新运行 skybot 即可再启动。':['You can close this window. Run skybot in the terminal to start again.','このウィンドウを閉じて大丈夫です。端末で skybot を再実行してください。'],
'人格':['Persona','人格'],'未命名配置':['Untitled profile','無題の設定'],'未命名人格':['Untitled persona','無題の人格'],
'已新建配置文件':['Profile created','設定ファイルを作成しました'],'已复制':['Copied','コピーしました'],
'配置已保存，立即生效':['Profile saved, effective now','設定を保存しました。即時有効'],
'人格已保存，新会话立即生效':['Persona saved, applies to new sessions','人格を保存しました。新セッションから有効'],
'已新建人格，填好提示词保存即可':['Persona created — fill in the prompt and save','人格を作成しました。プロンプトを書いて保存'],
'人格已导出为 .json':['Persona exported as .json','人格を .json で書き出しました'],
'已新建知识库':['Knowledge base created','ナレッジベースを作成しました'],
'正在切分文档…':['Splitting document…','ドキュメントを分割中…'],'上传失败：':['Upload failed: ','アップロード失敗：'],
'个片段':['chunks','チャンク'],'任务已保存':['Task saved','タスクを保存しました'],
'任务已启用':['Task enabled','タスクを有効化しました'],'任务已停用':['Task disabled','タスクを無効化しました'],
'正在执行…':['Running…','実行中…'],'执行结果：':['Result: ','実行結果：'],
'每天':['Daily','毎日'],'每周':['Weekly','毎週'],'可用':['Available','利用可'],
'已保存，正在重连':['Saved, reconnecting','保存しました。再接続中'],
'已启用，正在连接':['Enabled, connecting','有効化しました。接続中'],
'微信扫码连接':['WeChat QR login','WeChat QR ログイン'],'正在申请二维码…':['Requesting QR code…','QR コードを申請中…'],
'微信已连接':['WeChat connected','WeChat 接続済み'],'已提交，正在验证':['Submitted, verifying','送信しました。確認中'],
'已断开':['Disconnected','切断しました'],'配置提供商':['Configure provider','提供元を設定'],
'正在获取模型列表…':['Fetching model list…','モデル一覧を取得中…'],'获取失败：':['Fetch failed: ','取得失敗：'],
'提供商已保存':['Provider saved','提供元を保存しました'],'个模型':['models','モデル'],
'共':['Total','合計'],'个':['','件'],'先显示前':[', showing first', '、まず先頭'],
'个，可搜索缩小范围。':[' — search to narrow down.','件を表示。検索で絞り込めます。'],
'已安装。':['installed.','インストールしました。'],'已导入':['imported','取り込みました'],
'插件「':['Plugin "','プラグイン「'],'」已安装':['" installed','」をインストールしました'],
'」已导入':['" imported','」を取り込みました'],'模型回复「':['Model replied "','モデル返信「'],
'正在安装':['Installing','インストール中'],'安装完成':['installed','インストール完了'],
'没找到这个库':['Package not found','ライブラリが見つかりません'],
'SkyBOT 市场：GitHub 上带 skybot-plugin topic 的仓库。点安装会下载仓库插件包并导入。':['SkyBOT market: GitHub repos tagged skybot-plugin. Install downloads and imports the plugin.','SkyBOT マーケット：skybot-plugin topic の GitHub リポジトリ。インストールでダウンロードして取り込みます。'],
'插件等于在本机运行代码，只装信任来源。':['Plugins run code on this machine — only install trusted sources.','プラグインはこの端末でコードを実行します。信頼できるものだけ入れてください。'],
'警告：勾选后导出的文件里有明文密钥，谁拿到谁就能用你的 Key 和机器人 Token。':['Warning: the exported file will contain plaintext secrets. Anyone with it can use your keys and bot tokens.','警告：書き出したファイルに平文の秘密が入ります。入手した人はキーとボットトークンを使えます。'],
'只在自己两台机器之间搬配置时用，不要发给别人、不要传网盘公开链接。不勾选则密钥脱敏（留空），导入后补填。':['Only for moving config between your own machines. Do not share it or upload it publicly. Unchecked = secrets blanked, fill them in after import.','自分の端末間での移行専用。共有や公開アップロードは禁止。未チェックなら秘密は空欄になり、取り込み後に補填。'],
'数据':['Data','データ'],'日志':['Logs','ログ'],'模型':['Model','モデル'],'提供商':['Provider','提供元'],
'名称':['Name','名前'],'名字':['Name','名前'],'描述':['Description','説明'],'简介':['Description','説明'],
'作者':['Author','作者'],'地址':['Address','アドレス'],'端口':['Port','ポート'],'密码':['Password','パスワード'],
'账号':['Account','アカウント'],'登录':['Log in','ログイン'],'注册':['Register','登録'],
'连接':['Connect','接続'],'断开':['Disconnect','切断'],'启用中':['Enabled','有効'],
'默认':['Default','既定'],'自定义':['Custom','カスタム'],'必填':['Required','必須'],
'选填':['Optional','任意'],'留空':['blank','空欄'],'保存后':['After saving','保存後'],
'立即生效':['effective immediately','即時有効'],'重新':['again','再'],'失败':['failed','失敗'],
'成功':['succeeded','成功'],'请先':['Please first ','まず'],'请选择':['Please choose ','選択してください'],
'确定':['OK','OK'],'确认':['Confirm','確認'],'返回':['Back','戻る'],'下一步':['Next','次へ'],
'添加':['Add','追加'],'编辑':['Edit','編集'],'查看':['View','表示'],'下载':['Download','ダウンロード'],
'上传':['Upload','アップロード'],'导入':['Import','取り込む'],'文件':['File','ファイル'],
'文件夹':['Folder','フォルダ'],'链接':['Link','リンク'],'仓库':['Repo','リポジトリ'],
'搜索中':['Searching','検索中'],'加载中':['Loading','読み込み中'],'暂无':['None yet','まだありません'],
'还没有':['None yet','まだありません'],'全部':['All','すべて'],'其他':['Other','その他'],
'开启':['On','オン'],'关闭中':['Off','オフ'],'运行中':['Running','実行中'],'已停止':['Stopped','停止'],
'未连接':['Not connected','未接続'],'已连接':['Connected','接続済み'],'连接中':['Connecting','接続中'],
'唤醒':['Wake','起動'],'规则':['rules','ルール'],'提示词':['Prompt','プロンプト'],
'文档':['Document','ドキュメント'],'检索':['Search','検索'],'关键词':['Keyword','キーワード'],
'向量':['Vector','ベクトル'],'重排':['Rerank','リランク'],'语音':['Voice','音声'],'生图':['Image','画像生成'],
'对话':['Chat','対話'],'备份':['Backup','バックアップ'],'恢复':['Restore','復元'],
'清理':['Clean','整理'],'缓存':['Cache','キャッシュ'],'用量':['Usage','使用量'],
'外观设置':['Appearance','外観設定'],'字号':['Font size','文字サイズ'],'局域网':['LAN','LAN'],
'代理':['Proxy','プロキシ'],'镜像':['Mirror','ミラー'],'索引':['Index','索引'],
'官方源':['official source','公式ソース'],'环境':['Environment','環境'],'自检':['Self check','セルフチェック'],
'危险':['Danger','危険'],'重置':['Reset','リセット'],'停止':['Stop','停止'],'启动':['Start','開始'],
'重启':['Restart','再起動'],'刷新':['Refresh','更新'],'复制':['Copy','コピー'],'粘贴':['Paste','貼り付け'],
'选择':['Choose','選択'],'输入':['Enter','入力'],'填写':['Fill in','入力'],'不能为空':['must not be empty','空にできません'],
'格式':['Format','形式'],'不正确':['incorrect','正しくありません'],'不对':['invalid','不正'],
'稍等':['please wait','お待ちください'],'重试':['retry','再試行'],'检查':['Check','確認'],
'网络':['Network','ネットワーク'],'超时':['timed out','タイムアウト'],'未知':['Unknown','不明'],
'错误':['Error','エラー'],'警告':['Warning','警告'],'注意':['Note','注意'],
'秒':['s','秒'],'小时':['h','時間'],'天':['days','日'],'次':['times','回'],
'条':['','件'],'页':['page','ページ'],'组':['group','グループ'],'群':['group','グループ'],
'好友':['friend','友達'],'消息':['message','メッセージ'],'回复':['reply','返信'],
'指令':['command','コマンド'],'技能':['skill','スキル'],'工具':['tool','ツール'],
'权限':['permission','権限'],'管理员':['Admin','管理者'],'用户':['User','ユーザー'],
'本机':['this machine','この端末'],'电脑':['computer','パソコン'],'手机':['phone','スマホ'],
'版本':['Version','バージョン'],'最新':['latest','最新'],'当前':['current','現在'],
'历史':['History','履歴'],'记录':['Record','記録'],'统计':['Stats','統計'],
'总计':['Total','合計'],'平均':['Average','平均'],'最大':['Max','最大'],'最小':['Min','最小'],
'温度':['Temperature','温度'],'长度':['Length','長さ'],'数量':['Count','数量'],
'时间':['Time','時刻'],'日期':['Date','日付'],'今天':['Today','今日'],'明天':['Tomorrow','明日'],
'昨天':['Yesterday','昨日'],'上午':['AM','午前'],'下午':['PM','午後'],'晚上':['evening','夜'],
'凌晨':['early morning','未明'],'中午':['noon','正午'],'周一':['Mon','月曜'],'周二':['Tue','火曜'],
'周三':['Wed','水曜'],'周四':['Thu','木曜'],'周五':['Fri','金曜'],'周六':['Sat','土曜'],'周日':['Sun','日曜'],
};
/* 简→繁字表（界面常用字）+ 台湾用词覆盖 */
const S2T_PHRASE={'插件':'外掛','配置文件':'設定檔','机器人':'機器人','知识库':'知識庫','默认':'預設',
'保存':'儲存','搜索':'搜尋','导入':'匯入','导出':'匯出','链接':'連結','账号':'帳號','网络':'網路',
'内存':'記憶體','屏幕':'螢幕','菜单':'選單','文件夹':'資料夾','数据':'資料','信息':'資訊',
'设置':'設定','视频':'影片','软件':'軟體','硬件':'硬體','质量':'品質','用户':'使用者',
'服务器':'伺服器','程序':'程式','代码':'程式碼','文件':'檔案','图片':'圖片','照片':'相片',
'打开':'開啟','关闭':'關閉','启动':'啟動','运行':'執行','刷新':'重新整理','加载':'載入',
'卸载':'解除安裝','安装':'安裝','登录':'登入','注册':'註冊','密码':'密碼','主题':'主題',
'语言':'語言','简体':'簡體','繁体':'繁體','总览':'總覽','人格':'人格','任务':'任務',
'日志':'日誌','备份':'備份','恢复':'還原','清理':'清理','缓存':'快取','用量':'用量',
'外观':'外觀','控制台':'主控台','端口':'連接埠','局域网':'區域網路','代理':'代理',
'镜像':'鏡像','索引':'索引','环境':'環境','危险':'危險','重置':'重設','退出':'結束',
'选项':'選項','检查':'檢查','更新':'更新','修改':'修改','删除':'刪除','取消':'取消',
'确认':'確認','确定':'確定','返回':'返回','添加':'新增','编辑':'編輯','查看':'檢視',
'下载':'下載','上传':'上傳','仓库':'倉庫','市场':'市場','超时':'逾時','加载':'載入','官方':'官方','作者':'作者',
'简介':'簡介','描述':'描述','名称':'名稱','类型':'類型','状态':'狀態','版本':'版本',
'大小':'大小','常用':'常用','库名':'函式庫名','管理':'管理','已安装':'已安裝',
'对话':'對話','向量':'向量','重排':'重排','语音':'語音','生图':'生圖','可用':'可用',
'所属':'所屬','提供商':'提供商','模型':'模型','扩展':'擴充','功能':'功能',
'未来':'未來','系统':'系統','浅色':'淺色','深色':'深色','跟随':'跟隨','菜单':'選單'};
const S2T_PAIRS='这這个個们們为為与與语語设設动動启啟没沒码碼连連会會这這时時数數务務开開复復载載场場识識删刪选選败敗统統据據消消建建聊聊还還定定点點录錄页頁制制词詞号號态態关關对對网網钥鑰间間请請换換认認览覽执執确確并並扫掃链鏈档檔给給传傳计計问問员員登登状狀总總单單样樣从從者者么麼题題搜搜键鍵线線图圖唤喚说說话話单單从從应應电脑腦终終随隨类類编編则則让讓别別禁禁缓緩钟鐘储儲将將写寫菜单單说說词詞义義现現规規单單击擊击擊优優纯純见見温溫双雙击擊进進过過还還远遠运運达達选選适適应應边邊连連迟遲进進远遠违違邮郵邻鄰释釋里裡鉴鑑针針钉釘钱錢铁鐵银銀铜銅销銷锁鎖锅鍋锋鋒锐銳错錯锦錦键鍵锻鍛镀鍍镜鏡长長门門闪閃闭閉问問闯闖闲閒间間闹鬧阅閱队隊阶階阳陽阴陰际際陆陸陈陳陡陡险險随隨隐隱难難雾霧静靜非非面面革革音音页頁顶頂项項顺順须須预預领領频頻题題颜顏风風飞飛饭飯饮飲饰飾饱飽饲飼饥飢馆館马馬驱驅验驗惊驚骨骨高高鱼魚鸟鳥鸡雞鸣鳴鹅鵝丽麗麦麥黄黃黑黑点點齐齊龙龍龟龜';
const S2T={};for(let i=0;i+1<S2T_PAIRS.length;i+=2)S2T[S2T_PAIRS[i]]=S2T_PAIRS[i+1];
Object.assign(S2T,{'简':'簡','总':'總','扩':'擴','浅':'淺','随':'隨','检':'檢','错':'錯','误':'誤','险':'險','区':'區','库':'庫','测':'測','试':'試','输':'輸','执':'執','发':'發','钟':'鐘','历':'歷','滚':'滾','滤':'濾','导':'導','报':'報','备':'備','数':'數','缓':'緩','统':'統','观':'觀','标':'標','准':'準','网':'網','络':'絡','员':'員','开':'開','机':'機','闭':'閉','单':'單','击':'擊','内':'內','载':'載','夹':'夾','据':'據','现':'現','实':'實','时':'時','间':'間','连':'連','状':'狀','态':'態','线':'線','储':'儲','录':'錄','败':'敗','请':'請','换':'換','关':'關','键':'鍵','词':'詞','条':'條','暂':'暫','没':'沒','给':'給','仓':'倉','址':'址','装':'裝','读':'讀','对':'對','过':'過','卸':'卸','这':'這','规':'規','稍':'稍','命':'命','复':'復','立':'立','效':'效','会':'會','话':'話','填':'填','提':'提','示':'示','切':'切','档':'檔','传':'傳','段':'段','编':'編','辑':'輯','结':'結','获':'獲','交':'交','验':'驗','证':'證','断':'斷','扫':'掃','码':'碼','删':'刪','绑':'綁','识':'識','么':'麼','怎':'怎','样':'樣','为':'為','还':'還','经':'經','后':'後','里':'裡','边':'邊','远':'遠','长':'長','旧':'舊','坏':'壞','闲':'閒','热':'熱','凉':'涼','干':'乾','湿':'濕','轻':'輕','强':'強','难':'難','杂':'雜','红':'紅','蓝':'藍','绿':'綠','黄':'黃','银':'銀','铜':'銅','铁':'鐵','钢':'鋼','气':'氣','电':'電','声':'聲','图':'圖','画':'畫','书':'書','纸':'紙','笔':'筆','语':'語','节':'節','课':'課','学':'學','师':'師','户':'戶','业':'業','务':'務','问':'問','题':'題','办':'辦','处':'處','决':'決','计':'計','划':'劃','组':'組','织':'織','领':'領','导':'導','挥':'揮','则':'則','国':'國','社':'社','济':'濟','历':'歷','医':'醫','药':'藥','运':'運','动':'動','游':'遊','戏':'戲','乐':'樂','兴':'興','爱':'愛','欢':'歡','讨':'討','厌':'厭','担':'擔','紧':'緊','张':'張','奋':'奮','饿':'餓','伤':'傷','龄':'齡','岁':'歲','号':'號','周':'週','点':'點','来':'來','达':'達','离':'離','进':'進','飞':'飛','梦':'夢','记':'記','忆':'憶','认':'認','确':'確','错':'錯','异':'異','类':'類','别':'別','种':'種','形':'形','况':'況','级':'級','阶':'階','步':'步','骤':'驟','质':'質','价':'價','费':'費','钱':'錢','币':'幣','买':'買','卖':'賣','场':'場','邮':'郵','园':'園','馆':'館','影':'影','剧':'劇','厅':'廳','饭':'飯','车':'車','头':'頭','桥':'橋','楼':'樓','层':'層','门':'門','窗':'窗','户':'戶','墙':'牆','顶':'頂','阳':'陽','厨':'廚','卫':'衛','卧':'臥'});
function toTW(s){let out=String(s);const keep=[];
  for(const k of Object.keys(S2T_PHRASE).sort((a,b)=>b.length-a.length))
    out=out.split(k).join('\u0001'+(keep.push(S2T_PHRASE[k])-1)+'\u0002');
  out=out.replace(/[\u4e00-\u9fff]/g,c=>S2T[c]||c);
  return out.replace(/\u0001(\d+)\u0002/g,(m,i)=>keep[+i]);}
let curLang='zh';
const TR_KEYS=Object.keys(TR).sort((a,b)=>b.length-a.length);
function t_(s){
  if(s==null||curLang==='zh')return s;
  s=String(s);
  if(curLang==='zh-TW')return toTW(s);
  const idx=curLang==='ja'?1:0;
  const trimmed=s.trim();
  if(TR[trimmed])return s.replace(trimmed,TR[trimmed][idx]);
  let out=s;
  for(const k of TR_KEYS){if(k.length>=2&&out.includes(k))out=out.split(k).join(curLang==='en'?' '+TR[k][idx]+' ':TR[k][idx]);}
  if(curLang==='en')out=out.replace(/。/g,'. ').replace(/，/g,', ').replace(/：/g,': ')
    .replace(/「/g,'"').replace(/」/g,'"').replace(/（/g,' (').replace(/）/g,') ')
    .replace(/、/g,', ').replace(/？/g,'?').replace(/！/g,'!').replace(/；/g,'; ')
    .replace(/\s+/g,' ').replace(/ \./g,'.').replace(/ ,/g,',').trim();
  return out;
}
const _i18nOrig=new WeakMap();let _i18nBusy=false;
function _i18nSkip(el){return !el||el.closest('[data-no-i18n],.logbox,.chat-box,code,pre,script,style,textarea');}
function _i18nTextNode(node){
  if(!node.parentElement||_i18nSkip(node.parentElement))return;
  const cur=node.nodeValue;if(!cur)return;
  let rec=_i18nOrig.get(node);
  if(!rec||(cur!==rec.out&&cur!==rec.src)){rec={src:cur,out:cur};_i18nOrig.set(node,rec);}
  const next=curLang==='zh'?rec.src:t_(rec.src);
  if(next!==cur){rec.out=next;node.nodeValue=next;}
}
function _i18nAttrs(el){
  if(_i18nSkip(el))return;
  for(const attr of ['placeholder','title','aria-label']){
    const cur=el.getAttribute&&el.getAttribute(attr);if(!cur)continue;
    let rec=_i18nOrig.get(el);if(!rec){rec={};_i18nOrig.set(el,rec);}
    if(!rec[attr]||(cur!==rec[attr].out&&cur!==rec[attr].src))rec[attr]={src:cur,out:cur};
    const next=curLang==='zh'?rec[attr].src:t_(rec[attr].src);
    if(next!==cur){rec[attr].out=next;el.setAttribute(attr,next);}
  }
}
function translateAll(root){
  if(_i18nBusy||!root)return;_i18nBusy=true;
  try{
    const walker=document.createTreeWalker(root,NodeFilter.SHOW_TEXT);
    const nodes=[];while(walker.nextNode())nodes.push(walker.currentNode);
    nodes.forEach(_i18nTextNode);
    if(root.querySelectorAll)root.querySelectorAll('[placeholder],[title],[aria-label]').forEach(_i18nAttrs);
    if(root.getAttribute)_i18nAttrs(root);
  }finally{_i18nBusy=false;}
}
new MutationObserver(muts=>{
  if(_i18nBusy||curLang==='zh')return;
  for(const m of muts){
    if(m.type==='characterData')_i18nTextNode(m.target);
    else m.addedNodes.forEach(n=>{
      if(n.nodeType===3)_i18nTextNode(n);
      else if(n.nodeType===1)translateAll(n);});
  }
}).observe(document.body,{childList:true,subtree:true,characterData:true});
const _nativeConfirm=window.confirm.bind(window);
window.confirm=function(msg){return _nativeConfirm(t_(msg));};
const LANG_NAMES={'zh':'简体中文','zh-TW':'繁體中文','ja':'日本語','en':'English'};
function applyLanguage(lang){
  curLang=LANG_NAMES[lang]?lang:'zh';
  document.documentElement.lang=curLang==='zh'?'zh-CN':curLang;
  const lv=document.getElementById('langVal');if(lv)lv.textContent=LANG_NAMES[curLang];
  document.querySelectorAll('[data-lang-check]').forEach(el=>{
    el.textContent=el.dataset.langCheck===curLang?'✓':'';});
  translateAll(document.body);
  const active=document.querySelector('.nav-item.active');
  if(active&&TITLES[active.dataset.page]){
    document.getElementById('pageTitle').textContent=t_(TITLES[active.dataset.page][0]);
    document.getElementById('pageSub').textContent=t_(TITLES[active.dataset.page][1]);}
  updateThemeVal();
}
async function setLanguage(lang){
  applyLanguage(lang);closeOptions();
  if(S){S.config.settings.language=lang;
    try{await api('/api/settings/save',{settings:{language:lang}});}catch(e){}}
  toast({'zh':'语言：简体中文','zh-TW':'語言：繁體中文','ja':'言語：日本語','en':'Language: English'}[curLang]);
  if(typeof refresh==='function')refresh();
}
function updateThemeVal(){
  const tv=document.getElementById('themeVal');if(!tv)return;
  const mode=(S&&S.config.settings.themeMode)||document.documentElement.dataset.theme;
  const label=mode==='system'?'跟随系统':(document.documentElement.dataset.theme==='dark'?'深色':'浅色');
  tv.textContent=t_(label);
}
function setThemeMode(mode){
  const dark=mode==='dark'||(mode==='system'&&matchMedia('(prefers-color-scheme: dark)').matches);
  if(S)S.config.settings.themeMode=mode;
  setTheme(dark?'dark':'light',true);
  if(S)api('/api/settings/save',{settings:{themeMode:mode}}).catch(()=>{});
  updateThemeVal();closeOptions();
}
function toggleOptions(e){e.stopPropagation();
  document.getElementById('optionsMenu').classList.toggle('show');}
function closeOptions(){const m=document.getElementById('optionsMenu');
  if(m)m.classList.remove('show');}
function toggleOptSub(id){document.getElementById(id).classList.toggle('show');}
document.addEventListener('click',e=>{
  if(!e.target.closest('.opt-wrap'))closeOptions();});
function optCheckUpdate(){closeOptions();go('settings');checkUpdate();}
function optChangePassword(){
  closeOptions();
  openModal('修改密码',
    '<p class="muted small">'+t_('设置控制台管理员密码（局域网访问时要用）。')+'</p>'
    +'<input id="optPw1" type="password" placeholder="'+t_('新密码')+'" style="width:100%;margin-top:10px">'
    +'<input id="optPw2" type="password" placeholder="'+t_('再输一次')+'" style="width:100%;margin-top:10px">',
    '<button class="btn ghost" onclick="closeModal()">'+t_('取消')+'</button>'
    +'<button class="btn" onclick="doChangePassword()">'+t_('保存')+'</button>');
}
async function doChangePassword(){
  const p1=document.getElementById('optPw1').value;
  const p2=document.getElementById('optPw2').value;
  if(!p1){toast('先填新密码');return;}
  if(p1!==p2){toast('两次密码不一致');return;}
  try{await api('/api/settings/save',{settings:{adminPassword:p1}});
    closeModal();toast('密码已修改');refresh();
  }catch(e){toast(e.message);}
}

/* ---------- 启动 ---------- */
(async function init(){
  await refresh();
  if(S&&S.config.settings.mustChangePassword){
    openModal('请设置新密码',
      '<p class="muted small">你用的是终端日志里的初始密码（用户名 skybot）。'
      +'设置自己的密码后才能继续使用，登录会话保留 30 天。</p>'
      +'<input id="optPw1" type="password" placeholder="新密码（至少 8 位）" style="width:100%;margin-top:10px">'
      +'<input id="optPw2" type="password" placeholder="再输一次" style="width:100%;margin-top:10px">',
      '<button class="btn" onclick="doChangePassword()">保存新密码</button>');
  }
  if(S&&S.config.settings.theme)setTheme(S.config.settings.theme,false);
  if(S)applyLanguage(S.config.settings.language||'zh');
  if(S&&S.config.settings.pipMirror)
    document.getElementById('pipMirror').value=S.config.settings.pipMirror;
  if(S&&S.config.settings.autoCheckUpdate!==false)
    checkUpdate().then(()=>{const d=document.getElementById('updateDesc');
      if(d&&d.textContent.startsWith('有新版本'))toast(d.textContent);}).catch(()=>{});
  checkPluginUpdates(false);
  setInterval(async()=>{
    const active=document.querySelector('.page.show');
    await refresh();
    if(active&&active.id==='page-data')loadLogs();
  },5000);
})();
