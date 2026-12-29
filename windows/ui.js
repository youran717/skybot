/* SkyBOT 电脑版控制台 */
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
function toast(msg){const t=document.getElementById('toast');t.textContent=msg;t.classList.add('show');
  clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.classList.remove('show'),2600);}
function openModal(title,body,foot){document.getElementById('modalTitle').textContent=title;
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
  document.getElementById('pageTitle').textContent=TITLES[page][0];
  document.getElementById('pageSub').textContent=TITLES[page][1];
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
  if(sec<60)return '已运行 '+sec+' 秒';
  if(sec<3600)return '已运行 '+Math.floor(sec/60)+' 分钟';
  return '已运行 '+Math.floor(sec/3600)+' 小时 '+Math.floor(sec%3600/60)+' 分';
}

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
  document.getElementById('runSub').textContent=S.running?fmtUptime(S.uptimeSec)+' · 全部机器人自动连接':'全部机器人自动连接中';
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
function renderPlugins(){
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
      src="/plugin-pages/${encodeURIComponent(id)}/${encodeURIComponent(pages[0].name)}/"
      style="width:100%;height:520px;border:1px solid var(--border,#d7e6f5);border-radius:12px;background:#fff"></iframe>`,
    `<button class="btn ghost" onclick="closeModal()">关闭</button>`);
  const m=document.querySelector('.modal');if(m)m.style.width='880px';
}
function switchPluginPage(id,page){
  document.getElementById('plugPanelFrame').src=
    '/plugin-pages/'+encodeURIComponent(id)+'/'+encodeURIComponent(page)+'/';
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
async function deletePlugin(id){
  if(!confirm('卸载插件 '+id+'？插件文件和它的配置会删掉。'))return;
  await api('/api/plugins/delete',{id});toast('已卸载');refresh();
}
function fileToBase64(file){return new Promise((res,rej)=>{
  const r=new FileReader();
  r.onload=()=>res(r.result.split(',')[1]);
  r.onerror=rej;r.readAsDataURL(file);});}
async function installPluginFile(input){
  const f=input.files[0];if(!f)return;
  toast('正在安装插件…');
  try{const r=await api('/api/plugins/install-zip',{dataBase64:await fileToBase64(f)});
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
  toast('正在下载插件…');
  try{const r=await api('/api/plugins/install-link',{repo});
    closeModal();toast('插件「'+r.name+'」已导入'+(r.note?'（'+r.note+'）':''));
  }catch(e){toast('导入失败：'+e.message);}
  refresh();
}
let marketSource='skybot';let marketSourceInit=false;
document.getElementById('marketSourceTabs').addEventListener('click',e=>{
  const b=e.target.closest('button');if(!b)return;
  setMarketSource(b.dataset.src,true);
  loadMarket();
});
function setMarketSource(src,save){
  marketSource=src==='astrbot'?'astrbot':'skybot';
  document.querySelectorAll('#marketSourceTabs button').forEach(x=>
    x.classList.toggle('active',x.dataset.src===marketSource));
  if(save){ /* 切换状态记住：存进设置，下次打开还是这个市场 */
    if(S)S.config.settings.marketSource=marketSource;
    api('/api/settings/save',{settings:{marketSource}}).catch(()=>{});
  }
}
async function loadMarket(){
  if(!marketSourceInit&&S){marketSourceInit=true;
    setMarketSource(S.config.settings.marketSource||'skybot',false);}
  const note=document.getElementById('marketNote'),grid=document.getElementById('marketGrid');
  const q=(document.getElementById('marketSearch').value||'').trim();
  note.textContent=marketSource==='astrbot'
    ?'正在加载 AstrBot 官方插件市场…'
    :'正在加载 SkyBOT 市场（GitHub topic：skybot-plugin）…';
  grid.innerHTML='';
  try{
    const r=await api('/api/plugins/market?source='+marketSource
      +'&q='+encodeURIComponent(q)+'&limit=60');
    note.textContent=(r.note||'')+' 共 '+r.total+' 个'
      +(r.total>(r.items||[]).length?'，先显示前 '+(r.items||[]).length+' 个，可搜索缩小范围。':'。');
    grid.innerHTML=(r.items||[]).map((p,i)=>`
      <div class="card bot-card"><div class="bot-head">
        <div class="plug-ico" style="background:${PLUG_COLORS[i%PLUG_COLORS.length]}">
        <svg viewBox="0 0 24 24" fill="none" stroke-width="1.9" stroke-linecap="round"><path d="M9 3v4M15 3v4M6 7h12v4a6 6 0 0 1-12 0zM12 17v4"/></svg></div>
        <div style="min-width:0"><h3>${esc(p.displayName||p.name||p.id)}</h3>
        <div class="muted small">${esc(p.author||'未知作者')}${p.version?' · v'+esc(p.version):''} · ★ ${esc(p.stars||0)}</div></div></div>
        <p class="desc" style="margin:12px 0">${esc(p.description||'')}</p>
        <div class="bot-foot"><span class="tag">${p.format==='astrbot'?'AstrBot 插件':'SkyBOT 插件'}</span><span class="sp"></span>
        <button class="btn sm" onclick="installMarket('${esc(p.downloadUrl||p.repo||'')}')">安装</button></div></div>`).join('')
      ||'<p class="muted">'+(q?'没搜到匹配的插件，换个关键词试试。'
        :(marketSource==='astrbot'?'AstrBot 市场暂时没有插件条目。'
          :'市场里暂时没有 SkyBOT 插件（GitHub 上带 skybot-plugin topic 的仓库会出现在这里）'))+'</p>';
  }catch(e){note.textContent='市场加载失败：'+e.message;}
}
async function installMarket(link){
  if(!link){toast('这个插件没给仓库或下载地址');return;}
  toast('正在安装…');
  try{const r=await api('/api/plugins/install-link',{repo:link});
    toast('插件「'+r.name+'」已安装'+(r.note?'（'+r.note+'）':''));}
  catch(e){toast('安装失败：'+e.message);}
  refresh();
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
    <div class="kv"><span>SkyBOT 版本</span><b>电脑版 v${S.version}</b></div>
    <div class="kv"><span>Python 环境</span><b>内置 ${st.pythonVersion} · 已就绪</b></div>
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
    marketSource:marketSource,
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
      desc.textContent='有新版本 '+r.latest+'，但发布页里还没有 Windows 包（skybot-windows-*.exe），等发布后再来下载。';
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
async function resetAll(){
  if(!confirm('重置会清空全部配置与数据（会先自动备份）。确定重置？'))return;
  if(!confirm('再确认一次：机器人、提供商、人格、知识库都会恢复默认。'))return;
  await api('/api/reset',{});toast('已重置');refresh();
}
async function quitApp(){
  if(!confirm('退出 SkyBOT 并停止全部机器人？'))return;
  try{await api('/api/quit',{});}catch(e){}
  document.body.innerHTML='<div style="display:grid;place-items:center;height:100vh;font-family:sans-serif"><div style="text-align:center"><h2>SkyBOT 已退出</h2><p style="color:#6b87a3">可以关闭这个窗口了。重新双击 exe 即可再启动。</p></div></div>';
}


/* ---------- 右上角选项菜单（照 AstrBot） ---------- */
const I18N={选项:'Options',检查更新:'Check for updates',语言:'Language',主题:'Theme',浅色:'Light',深色:'Dark',跟随系统:'System',修改密码:'Change password',系统设置:'Settings',退出:'Quit',系统:'System',扩展功能:'Extensions',总览:'Overview',机器人:'Bots',模型提供商:'Providers',插件:'Plugins',配置文件:'Profiles',数据与日志:'Data & Logs',人格设定:'Persona',知识库:'Knowledge',未来任务:'Tasks'};
let curLang='zh';
function applyLanguage(lang){
  curLang=lang==='en'?'en':'zh';
  document.documentElement.lang=curLang==='en'?'en':'zh-CN';
  document.querySelectorAll('[data-i18n]').forEach(el=>{
    const zh=el.dataset.i18n;
    el.textContent=curLang==='en'?(I18N[zh]||zh):zh;});
  document.querySelectorAll('.nav-label,.nav-item span').forEach(el=>{
    const zh=el.dataset.zh||el.textContent.trim();
    if(!el.dataset.zh)el.dataset.zh=zh;
    if(I18N[zh])el.textContent=curLang==='en'?I18N[zh]:zh;});
  const lv=document.getElementById('langVal');if(lv)lv.textContent=curLang==='en'?'English':'简体中文';
  const cz=document.getElementById('langCheckZh'),ce=document.getElementById('langCheckEn');
  if(cz)cz.textContent=curLang==='zh'?'✓':'';
  if(ce)ce.textContent=curLang==='en'?'✓':'';
  updateThemeVal();
}
async function setLanguage(lang){
  applyLanguage(lang);closeOptions();
  if(S){S.config.settings.language=lang;
    try{await api('/api/settings/save',{settings:{language:lang}});}catch(e){}}
  toast(lang==='en'?'Language: English (main labels)':'语言：简体中文');
}
function updateThemeVal(){
  const tv=document.getElementById('themeVal');if(!tv)return;
  const mode=(S&&S.config.settings.themeMode)||document.documentElement.dataset.theme;
  const label=mode==='system'?'跟随系统':(document.documentElement.dataset.theme==='dark'?'深色':'浅色');
  tv.textContent=curLang==='en'?(I18N[label]||label):label;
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
  openModal(curLang==='en'?'Change password':'修改密码',
    '<p class="muted small">'+(curLang==='en'?'Set the console admin password (required for LAN access).':'设置控制台管理员密码（局域网访问时要用）。')+'</p>'
    +'<input id="optPw1" type="password" placeholder="'+(curLang==='en'?'New password':'新密码')+'" style="width:100%;margin-top:10px">'
    +'<input id="optPw2" type="password" placeholder="'+(curLang==='en'?'Confirm password':'再输一次')+'" style="width:100%;margin-top:10px">',
    '<button class="btn ghost" onclick="closeModal()">'+(curLang==='en'?'Cancel':'取消')+'</button>'
    +'<button class="btn" onclick="doChangePassword()">'+(curLang==='en'?'Save':'保存')+'</button>');
}
async function doChangePassword(){
  const p1=document.getElementById('optPw1').value;
  const p2=document.getElementById('optPw2').value;
  if(!p1){toast(curLang==='en'?'Enter a password':'先填新密码');return;}
  if(p1!==p2){toast(curLang==='en'?'Passwords do not match':'两次密码不一致');return;}
  try{await api('/api/settings/save',{settings:{adminPassword:p1}});
    closeModal();toast(curLang==='en'?'Password updated':'密码已修改');refresh();
  }catch(e){toast(e.message);}
}

/* ---------- 启动 ---------- */
(async function init(){
  await refresh();
  if(S&&S.config.settings.theme)setTheme(S.config.settings.theme,false);
  if(S)applyLanguage(S.config.settings.language||'zh');
  if(S&&S.config.settings.pipMirror)
    document.getElementById('pipMirror').value=S.config.settings.pipMirror;
  if(S&&S.config.settings.autoCheckUpdate!==false)
    checkUpdate().then(()=>{const d=document.getElementById('updateDesc');
      if(d&&d.textContent.startsWith('有新版本'))toast(d.textContent);}).catch(()=>{});
  setInterval(async()=>{
    const active=document.querySelector('.page.show');
    await refresh();
    if(active&&active.id==='page-data')loadLogs();
  },5000);
})();
