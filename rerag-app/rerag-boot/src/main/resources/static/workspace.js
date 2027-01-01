import {quotaError, readLive, recoverLive, resumeHeaders, modes, summary, stageLabel} from './live.js';
const $ = id => document.getElementById(id);
const local = document.querySelector('[name="rerag-access"]').content === 'local';
const paths = {
 star:'M12 1Q13 11 22 12Q13 13 12 23Q11 13 2 12Q11 11 12 1Z',
 spark:'M10 4Q11 12 19 13Q11 14 10 22Q9 14 1 13Q9 12 10 4ZM18 2v6m-3-3h6',
 grid:'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
 people:'M2 20v-1a5 5 0 0 1 5-5h4a5 5 0 0 1 5 5v1M13 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0Zm4-4a4 4 0 0 1 0 8m1 3q4 1 4 6',
 shield:'M12 2 21 6v6q-1 7-9 10-8-3-9-10V6zM8 12l3 3 5-6',
 help:'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM9 9a3 3 0 1 1 4.5 2.6Q12 12.5 12 14m0 3v.1',
 keys:'M4 5h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V7q0-2 2-2Zm2 4h.3m3.5 0h.3m3.5 0h.3m3.5 0h.3M6 12h.3m3.5 0h.3m3.5 0h.3m3.5 0h.3M8 15.5h8',
 chat:'M6 19l-3 2V6a3 3 0 0 1 3-3h12a3 3 0 0 1 3 3v10a3 3 0 0 1-3 3zM8 9h8M8 13h5',
 plus:'M12 5v14M5 12h14', close:'M6 6l12 12M18 6 6 18', more:'M4 12h.6M11.7 12h.6M19.4 12h.6',
 books:'M4 4h4v16H4zM11 4v16M14 5l4-1 3 15-4 1zM4 9h4', layers:'m12 3 10 5-10 5L2 8zM3 12l9 5 9-5M3 16l9 5 9-5',
 panel:'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2ZM9 4v16M5.5 9h1',
 search:'M17 10.5A6.5 6.5 0 1 1 4 10.5a6.5 6.5 0 1 1 13 0Zm-2 5L21 21',
 scan:'M3 8V5a2 2 0 0 1 2-2h3m8 0h3a2 2 0 0 1 2 2v3M3 16v3a2 2 0 0 0 2 2h3m8 0h3a2 2 0 0 0 2-2v-3M15.5 11.5a4 4 0 1 1-8 0 4 4 0 0 1 8 0Zm-1 3 3 3',
 external:'M6 18 18 6M7 6h11v11', activity:'M2 12h5l3-8 4 16 3-8h5', settings:'M3 7h5m4 0h9M3 17h10m4 0h4M12 7a2 2 0 1 1-4 0 2 2 0 0 1 4 0Zm5 10a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z',
 book:'M12 6Q8 3 2 5v14q6-2 10 1 4-3 10-1V5q-6-2-10 1v14',
 bolt:'M14 2 4 14h7l-1 8 10-12h-7z',down:'m6 9 6 6 6-6',arrow:'M12 20V4m-7 7 7-7 7 7',
 rotate:'M20 10a8 8 0 0 0-14-4l-2 3m0-5v5h5M4 14a8 8 0 0 0 14 4l2-3m0 5v-5h-5',
 compare:'M9 4H6a2 2 0 0 0-2 2v12q0 2 2 2h3m6-16h3q2 0 2 2v12q0 2-2 2h-3M12 3v18M7 8h2m6 0h2M7 12h2m6 0h2',
 idea:'M9 18h6m-5 3h4m-5-6C9 13 6 12 6 8a6 6 0 0 1 12 0c0 4-3 5-3 7z',
 code:'m7 7-5 5 5 5m10-10 5 5-5 5m-3-14-4 18', copy:'M8 8h12v13H8zM4 16V3h12',
 up:'M3 10h4v11H3zM7 10l4-4 1-4q4 0 3 5l-.5 2H20q2 0 1 4l-2 7H7',
 dislike:'M3 14h4V3H3zM7 14l4 4 1 4q4 0 3-5l-.5-2H20q2 0 1-4l-2-7H7',
 right:'m9 6 6 6-6 6', doc:'M5 3h9l5 5v13H5zM14 3v5h5M9 12h6m-6 4h5'
};
function icon(name) {
 const ns='http://www.w3.org/2000/svg';
 const svg=document.createElementNS(ns,'svg'), line=document.createElementNS(ns,'path');
 svg.setAttribute('viewBox','0 0 24 24'); svg.setAttribute('aria-hidden','true');
 svg.classList.add('ico'); line.setAttribute('d',paths[name]);svg.append(line);return svg;
}
document.querySelectorAll('[data-icon]').forEach(e=>e.prepend(icon(e.dataset.icon)));
function node(tag,cls='',text='') {
 const n = document.createElement(tag);n.className=cls;n.textContent=text;return n;
}
function btn(text,action,cls='',glyph='',title='') {
 const n=node('button',cls,text);n.type='button';n.onclick=action;
 if(glyph)n.prepend(icon(glyph));
 if(title){n.title=title;n.setAttribute('aria-label',title)}
 return n;
}
function optionList(options,id,value) {
 const select = $(id) || node('select');
 select.replaceChildren(...Object.entries(options).map(([key,label])=>new Option(label,key)));
 select.value=value;return select;
}
function info(key,value) {
 const row=node('div','info');row.append(node('span','',key),node('span','',value??'—'));return row;
}
function field(label,control) {
 const wrap=node('label','field',label); wrap.append(control);return wrap;
}
let timer;
function notify(message) {
 $('toast').textContent=message;$('toast').hidden=false;clearTimeout(timer);
 timer=setTimeout(()=>$('toast').hidden=true,3500);
}

// A static field of fine curves. Repaint only when the welcome area changes size.
const ribbon = $('ribbon');
function drawRibbon() {
  const width = ribbon.clientWidth, height = ribbon.clientHeight;
  if (!width || !height) return;
  const scale = Math.min(devicePixelRatio, 2);
  ribbon.width = Math.round(width * scale);
  ribbon.height = Math.round(height * scale);
  const ctx = ribbon.getContext('2d');
  if (!ctx) return;
  ctx.scale(scale, scale);
  const colors = ctx.createLinearGradient(0, 0, width, 0);
  for (const [at, color] of [[0,'#6888ff'],[.18,'#7e95ff'],[.38,'#97bfff25'],[.62,'#a8c4ff22'],[.84,'#8499ff'],[1,'#ab83ff']]) {
    colors.addColorStop(at, color);
  }
  ctx.strokeStyle = colors;
  const curve = (u, v) => {
    const arch = Math.sin(2 * Math.PI * (u * 1.21 - v * .26 + .22));
    const wave = Math.sin(2 * Math.PI * (u * 1.87 + v * .12 - .18));
    return height * (.49 + (v - .5) * .2 + arch * .16 + wave * .095);
  };
  const strokes = width<650?28:43;
  for (let i = 0; i <= strokes; i++) {
    const v = i / strokes;
    ctx.beginPath();
    for (let px = 0; px < width + 4; px += 3) ctx.lineTo(px, curve(px / width, v));
    ctx.globalAlpha = .13 + .34 * Math.sin(v * Math.PI);
    ctx.lineWidth = .84;
    ctx.stroke();
  }
  // Stationary points along the outer edges, with repeatable positions after resize.
  ctx.fillStyle = colors;
  for (let i = 0; i < 190; i++) {
    const u = (i * .618034) % 1;
    const y = curve(u, (i * .47) % 1) + Math.sin(i * .76) * height * .18;
    ctx.beginPath();
    ctx.arc(u * width, y, i % 11 ? .85 : 2, 0, Math.PI * 2);
    ctx.globalAlpha = i % 3 ? .36 : .65;
    ctx.fill();
  }
}
new ResizeObserver(drawRibbon).observe(ribbon);
const titles = {
 ch00:'学习指引与验收标准', ch01:'项目概述与阶段目标', ch02:'RAG 基础概念', ch03:'整体架构设计',
 ch04:'基础 RAG 设计', ch05:'基础 RAG · Java 实战', ch07:'混合检索与优化设计',ch08:'检索优化 · Java 实战',
 ch10:'高级 RAG 架构设计',ch11:'高级策略 · Java 实战',ch13:'Agentic RAG 设计',ch14:'Agentic RAG · Java 实战',
 ch16:'项目介绍与简历模板',ch17:'面试题库'
};
const improvementEnabled=!local||document.documentElement.hasAttribute('data-feedback-preview');
const strategies={RERAG:'ReRAG',NAIVE:'Naive',ADVANCED:'Advanced',SELF_RAG:'Self-RAG',CRAG:'CRAG',ADAPTIVE:'Adaptive',AGENTIC:'Agentic'};
if(improvementEnabled)strategies.FEEDBACK='反馈优化通道';
const expansions={NONE:'默认',AUTO:'自动识别意图',REWRITE:'查询改写',HYDE:'HyDE 假设答案',MULTI_QUERY:'多查询扩展'};
const engines={ELASTICSEARCH:'Elasticsearch',MILVUS:'Milvus'};
const reasons={NO_EVIDENCE:'没有找到足够的相关资料。试试补充具体章节或术语。',VERIFICATION_FAILED:'回答未通过引用或数值核验。可在检索测试中核对原文。',CONFLICT:'资料之间存在冲突，暂时无法给出确定答案。',GENERATION_REFUSED:'现有资料不足以可靠回答这个问题。',GENERATION_UNAVAILABLE:'生成服务暂时不可用，请稍后重试。'};
let token='',docs=[],online=false,busy=false,current='',expansion='NONE',engine='ELASTICSEARCH';
let actor='learner';
let signedIn=false,browserSession=false,loginMode='password';
const loginChannel=!local && window.BroadcastChannel ? new BroadcastChannel('rerag-auth') : null;
if(loginChannel)loginChannel.onmessage=()=>{if(!token)endSession()};
async function browserAuth(path,data) {
 const response=await fetch('./api/v1/auth/'+path,{
   method:data?'POST':'GET',headers:{'X-Rerag-Browser':'1','Content-Type':'application/json'},
   body:data?JSON.stringify(data):undefined,cache:'no-store',redirect:'error',signal:AbortSignal.timeout(12000)
 });
 if(!response.ok) throw Error(({401:'账号或密码错误，或账号未启用。首次使用请先设置密码。',429:'尝试次数过多，请稍后重试。'})[response.status]||'登录服务暂时不可用，请稍后重试。');
 return response;
}
async function restoreAccount(){
 const state=await browserAuth('status').then(r=>r.json()).catch(()=>null);
 if(!state||online||token)return;
 loginMode=state.sso?'sso':state.local?'password':'token';
 if(state.actor){
   actor=state.actor;browserSession=true;
   await connect().catch(e=>{
     $('account').textContent=actor;
     $('role').textContent='账号与权限';
     notify(e.message);
   });
 }
}
// Polling never extends the idle deadline. A revocation clears even a page left open.
async function verifyBrowserSession(){
 if(!browserSession||document.hidden)return;
 const state=await browserAuth('status').then(r=>r.json()).catch(()=>null);
 if(state&&state.actor!==actor)endSession();
}
if(!local){
 window.setInterval(verifyBrowserSession,30000);
 document.addEventListener('visibilitychange',verifyBrowserSession);
}
async function signOut(){
 if(browserSession){
   try{await browserAuth('logout',{});loginChannel?.postMessage('changed')}
   catch{notify('未能退出，请检查网络后重试');return}
 }
 endSession();
}
// Manual accounts may change only after a fresh page has discarded all in-memory chat state.
function endSession(){
 token='';
 location.reload();
}
window.addEventListener('pageshow',event=>{if(!local&&event.persisted)endSession()});
let historyKey;
function loadHistoryIndex(){
 historyKey='rerag.course.history.v1:'+location.pathname.replace(/index\.html$/,'')+(local?'':':'+actor);
 ids=[];
 try {
  const data=JSON.parse(localStorage.getItem(historyKey)||'[]');
  if(Array.isArray(data)) ids=data.filter(x=>typeof x==='string'&&/^[a-zA-Z0-9_-]{1,100}$/.test(x)).slice(0,24);
 } catch {}
}
const memory=new Map();
let ids=[];
if(local)loadHistoryIndex();
function keepIds() {
 try {localStorage.setItem(historyKey,JSON.stringify(ids))} catch {}
}
const media=matchMedia('(max-width:900px)');
function menuState(){
 const open=media.matches?document.body.classList.contains('mobile'):!document.body.classList.contains('collapsed');
 $('nav').setAttribute('aria-expanded',String(open));
 document.querySelector('main').inert = media.matches && open;
}
function hideMenu(){
 const wasOpen=document.body.classList.contains('mobile');
 document.body.classList.remove('mobile');
 menuState();
 if(wasOpen)$('nav').focus();
}
$('shade').onclick=$('closeNav').onclick=hideMenu;
$('nav').onclick=()=>{
 document.body.classList.toggle(media.matches?'mobile':'collapsed');
 menuState();
 if (media.matches)$('closeNav').focus();
};
media.onchange=hideMenu;
menuState();
const box=$('drawer'),details=$('details');
function openPanel(title,...nodes) {
 hideMenu();$('dialogTitle').textContent=title;details.replaceChildren(...nodes);
 if(!box.open)box.showModal();
 else $('close').focus();
 box.scrollTop=0;
}
$('close').onclick=()=>box.close();
box.onclick=e=>{if(e.target===box&&e.clientX<box.getBoundingClientRect().left)box.close()};
function status(state,text) {
 $('health').className='status '+state;$('health').lastElementChild.textContent=text;
}
let streaming=false;
$('depth').onchange=()=>{
 const mode=$('depth').value;
 $('depthName').textContent=modes[mode];
 $('thinking').classList.toggle('deep',mode!=='FAST');
};
async function api(path,body,options=false,signal=null,live=null) {
 const headers={'Content-Type':'application/json','X-Rerag-UI':'course'};
 if(!local){
   headers['X-User-Id']=actor;
   if(browserSession)headers['X-Rerag-Browser']='1';
   else headers.Authorization='Bearer '+token;
 }
 if(options && $('strategy').value==='FEEDBACK')headers['X-Rerag-Rollout']='feedback';
 else if(options){
   headers['X-Rerag-Strategy']=$('strategy').value;
   headers['X-Rerag-Expansion']=expansion;
   headers['X-Rerag-Backend']=engine;
 }
 if(live){
   headers.Accept='text/event-stream';
   headers['X-Rerag-Mode']=live.mode;
 }
 const send=async(cursor)=>{
   let response;
   try {
    response=await fetch('./api/v1/'+path,{method:body?'POST':'GET',headers:{...headers,...resumeHeaders(cursor)},
      cache:'no-store',redirect:'error',body:body&&JSON.stringify(body),signal:signal?AbortSignal.any([signal,AbortSignal.timeout(155000)]):AbortSignal.timeout(155000)});
   } catch {
    if(signal?.aborted) throw Error('已停止等待。服务端可能仍在处理本次请求。');
    throw Object.assign(Error('连接中断或请求超时。请检查网络和后端服务。'),{transport:true});
   }
   if(!response.ok){
     if(response.status===429) throw quotaError(response.headers.get('Retry-After'));
     if(response.status===401){
       if(signedIn&&!local)endSession();
       token='';online=false;status('failed',local?'登录已失效':'请登录')}
     throw Object.assign(Error(({400:'请检查问题内容和检索设置。',401:local?'学习者身份失效，请重新启动工作台。':'账号或令牌无效，请重新登录。',403:'当前身份没有访问权限。',404:'没有找到这条记录。',409:'知识版本或请求状态发生变化，请刷新后重试。',502:'无法连接小主机，请重新启动工作台。',503:'服务暂时不可用，请检查模型或向量版本。'})[response.status]||'请求未完成，HTTP '+response.status),{status:response.status});
   }
   return response;
 };
 if(live){
   const result=await recoverLive(body,signal,async(event,cursor)=>readLive(await send(cursor),event,cursor),live.event);
   return {...result.answer,live:result.stats};
 }
 const response=await send();
 if(path==='knowledge-bases/course/documents'){
   $('telecom').hidden=response.headers.get('X-Rerag-Telecom')!=='1';
   streaming=response.headers.get('X-Rerag-Live')==='38';
   $('thinking').hidden=!streaming;
 }
 return response.json();
}
async function connect() {
 if(!local&&!token&&!browserSession){status('','请登录');return false}
 status('','连接中');
 try{
   const r=await api('knowledge-bases/course/documents');
   docs=r.documents.sort((a,b)=>a.documentId.localeCompare(b.documentId));
   $('count').textContent=docs.length;
   $('subtitle').textContent=docs.length?'从 '+docs.length+' 篇课程文档中查找答案，附上原文出处':'课程知识库暂时没有已发布的文档';
   const initial=!online;
   if(initial&&!local){
     signedIn=true;
     loadHistoryIndex();
     $('role').textContent=actor;
     $('account').textContent='课程用户';
   }
   online=true;$('health').title='点击重新连接';status('online','服务在线');renderHistory();
   if(initial)restoreTitles();
   return true;
 }catch(e){
   if(e.status===401&&signedIn&&!local)endSession();
   online=false;
   status('failed',local?'连接失败':'请登录');
   throw e;
 }
}
function profile(){
 if(local||online||browserSession){
   const hint=node('p','text',local?'工作台已使用课程学习者身份登录。关闭启动终端会断开连接。':
     browserSession?(online?'本浏览器的问答与管理平台共享登录状态。':'请检查账号是否有课程知识库的读取权限。'):'令牌仅保留在当前标签页。');
   const action=local?btn('重新连接',refresh,'secondary','rotate'):btn('退出登录',signOut,'secondary');
   const controls=browserSession?[btn('账号安全与在线会话',()=>location.assign('./account.html'),'primary','shield')]:[];
   openPanel('当前身份',info('账号',actor),info('当前工作台','课程知识库'),hint,...controls,action);
   return;
 }
 loginPanel(loginMode==='token');
}
function loginPanel(useToken){
 const sso=loginMode==='sso'&&!useToken;
 const form=node('form','signin-form'),msg=node('p','warning');msg.hidden=true;msg.role='alert';
 const username=node('input');username.value=actor;username.required=true;username.maxLength=64;username.autocomplete='username';
 const pwd=node('input');pwd.type='password';pwd.autocomplete=useToken?'off':'current-password';pwd.required=true;
 pwd.placeholder=useToken?'输入访问令牌':'输入密码';
 const login=node('button','primary',sso?'企业单点登录':'登录');login.type='submit';
 form.append(node('p','text',useToken?'令牌仅在当前标签页使用。':'请使用有课程知识库权限的组织账号。'));
 if(!sso)form.append(field('账号',username),field(useToken?'访问令牌':'密码',pwd));
 if(!useToken&&!sso){
   const links=node('div','auth-links');
   for(const [label,view] of [['首次设置密码','activate'],['忘记密码？','recover']]){
     const link=node('a','',label);link.href='./account.html?view='+view;links.append(link);
   }
   form.append(links);
 }
 form.append(msg,login);
 if(loginMode!=='token')form.append(btn(useToken?'返回常规登录':'使用访问令牌',()=>loginPanel(!useToken),'secondary'));
 form.onsubmit=async e=>{
   e.preventDefault();login.disabled=true;msg.hidden=true;
   const secret=pwd.value;pwd.value='';
   try{
     if(sso){location.assign((await (await browserAuth('sso',{})).json()).url);return}
     actor=username.value.trim();
     if(useToken)token=secret.trim();
     else{
       await browserAuth('login',{actor,password:secret});
       browserSession=true;loginChannel?.postMessage('changed');
     }
     if(await connect()){box.close();$('q').focus()}
   }catch(err){
     token='';msg.hidden=false;msg.textContent=err.message;
     if(browserSession){form.replaceChildren(msg,btn('退出登录',signOut,'secondary'));msg.hidden=false}
   }finally{login.disabled=false}
 };
 openPanel('登录课程知识库',form);
 if(!sso)pwd.focus();
}
async function refresh(){
 if(!local&&!token&&!browserSession)return profile();
 box.close();
 try{await connect();notify('已重新连接课程知识库')}catch(e){notify(e.message)}
}
function ready(){
 if(online)return true;
 if(local)refresh();else profile();return false;
}
$('profile').onclick=profile;
$('health').onclick=refresh;
function mode(value){
 $('strategy').value=value;$('model').textContent=strategies[value];
}
optionList(strategies,'strategy','RERAG');
$('strategy').onchange=e=>mode(e.target.value);
$('settings').onclick=()=>{
 const a=optionList(strategies,'', $('strategy').value);
 const b=optionList(expansions,'',expansion);
 const c=optionList(engines,'',engine);
 a.onchange=()=>{b.disabled=c.disabled=a.value==='FEEDBACK'};a.onchange();
 openPanel('检索设置',field('问答策略',a),field('查询扩展',b),field('检索后端',c),
  node('p','text',improvementEnabled?'设置对下一条问题生效。反馈优化通道由管理员配置灰度策略，未发布时请使用普通策略。':'设置对下一条问题生效。Milvus 依赖已同步的向量版本。'),
  btn('应用设置',()=>{mode(a.value);expansion=b.value;engine=c.value;box.close();notify('已应用 '+strategies[a.value]+' · '+engines[engine])},'primary'));
};
function item(heading,summary,action){
 const n=btn('',action,'item');
 const label=node('span','',heading),mark=node('span','tileicon'),arrow=node('span');
 mark.append(icon('doc'));arrow.append(icon('right'));label.append(node('small','',summary));
 n.append(mark,label,arrow);return n;
}
function library(){
 if(!ready())return;
 const list=node('div'),input=node('input'); input.type='search';input.placeholder='搜索标题或章节编号';
 input.setAttribute('aria-label','搜索知识库文档');
 const show=()=>{
  const filtered=docs.filter(d=>(d.documentId+(titles[d.documentId]||'')).toLowerCase().includes(input.value.trim().toLowerCase()));
  list.replaceChildren(...filtered.map(d=>item(titles[d.documentId]||d.documentId,d.documentId+'  ·  '+d.chunkCount+' 个片段  ·  v'+d.version,()=>{
    const title=titles[d.documentId]||d.documentId;
    openPanel(title,info('文档编号',d.documentId),info('发布版本',d.version),info('知识片段',d.chunkCount),
     info('最近更新',new Date(d.updatedAt).toLocaleString('zh-CN')),
     node('p','text','将章节名放进问题，帮助系统定位资料。检索范围仍为整个课程知识库。'),
     btn('围绕本章提问',()=>{box.close();fill('关于《'+title+'》（'+d.documentId+'），')},'primary','book'));
  })));
  if(!filtered.length)list.append(node('p','empty','未找到匹配文档'));
 };
 input.oninput=show;show();
 openPanel('课程知识库',node('p','text','已发布 '+docs.length+' 篇文档，共 '+docs.reduce((s,d)=>s+d.chunkCount,0).toLocaleString('zh-CN')+' 个知识片段'),input,list);
}
$('scope').onclick=$('library').onclick=library;
$('search').onclick=()=>{
 if(!ready())return;
 const form=node('form'),input=node('input'),go=node('button','primary','检索'),row=node('div','row'),out=node('div');
 input.required=true;input.maxLength=2000;input.placeholder='例如：混合检索的动态权重';input.value=$('q').value;
 input.setAttribute('aria-label','检索内容');row.append(input,go);
 form.append(node('p','text','通过 Elasticsearch 比较四种排名的前五条结果，仅检索原文，不生成回答。'),row,out);
 form.onsubmit=async e=>{
   e.preventDefault();if(!input.value.trim())return;go.disabled=true;out.replaceChildren(node('div','waiting','正在检索…'));
   try{
    const {rankings:r}=await api('lab/rank',{question:input.value.trim(),dimensions:{}});
    const tabs=node('div','tabs'),hits=node('div');
    const activate=key=>{
     [...tabs.children].forEach(b=>b.classList.toggle('selected',b.dataset.key===key));
     hits.replaceChildren(...r[key].map((c,i)=>item((i+1)+'. '+docName(c),c.text.slice(0,95),()=>showSource(c,i,()=>openPanel('检索测试',form)))));
     if(!r[key].length)hits.append(node('p','text','没有召回匹配片段'));
    };
    for(const [key,label] of Object.entries({ranked:'精排',fused:'融合',dense:'向量',lexical:'关键词'})){
     const tab=btn(label,()=>activate(key));tab.dataset.key=key;tabs.append(tab);
    }
    out.replaceChildren(tabs,hits);
    if(!r.vectorAvailable||r.rerankStatus==='FALLBACK')out.prepend(node('p','warning','部分检索能力不可用，已降级。'));
    activate('ranked');
   }catch(err){out.replaceChildren(node('p','warning',err.message))}
   finally{go.disabled=false}
 };
 openPanel('检索测试',form);input.focus();
};
function docName(c){
 const id=c.chunkId.split(':')[0];
 if(id==='observation')return '工单进度 · 本次查询';
 if(id.startsWith('main46-'))return c.text.match(/【(.+?)】/)?.[1]||id;
 return titles[id]||id;
}
function sourceLocation(c) {
 const match=c.sourceAnchor?.match(/#L(\d+)(?:-L?(\d+))?$/);
 if(!match)return '';
 return '第 '+match[1]+(match[2]&&match[2]!==match[1]?'–'+match[2]:'')+' 行';
}
// Render only emphasis and inline code. Never insert model or document text as HTML.
function formatted(target,value) {
 for(const piece of value.split(/(\*\*[^*\n]+\*\*|`[^`\n]+`)/g)){
  if(/^\*\*[^*]+\*\*$/.test(piece))target.append(node('strong','',piece.slice(2,-2)));
  else if(/^`[^`]+`$/.test(piece))target.append(node('code','',piece.slice(1,-1)));
  else target.append(piece);
 }
}
function showSource(c,i,back,all=[]){
 const id=c.chunkId.split(':')[0];
 const anchor=(c.sourceAnchor||'').replace(/#L\d+(?:-L?\d+)?$/,'').replaceAll('/',' / ');
 const label=[id,'v'+c.documentVersion,sourceLocation(c)].filter(Boolean).join(' · ');
 const evidence=node('div','evidence');
 formatted(evidence,c.text);
 const actions=node('div','source-actions');
 if(back)actions.append(btn('返回排名',back,'secondary'));
 if(all.length>1){
   const prev=btn('上一条',()=>showSource(all[i-1],i-1,null,all),'secondary');
   const next=btn('下一条',()=>showSource(all[i+1],i+1,null,all),'secondary');
   prev.disabled=i===0;next.disabled=i===all.length-1;
   actions.append(prev,next);
 }
 const copy=btn('复制原文',async()=>{
   try{await navigator.clipboard.writeText(c.text);copy.textContent='已复制'}
   catch{copy.textContent='请手动复制'}
 },'secondary','copy');
 actions.append(copy);
 openPanel('引用原文 '+(i+1)+(all.length>1?' / '+all.length:''),node('h3','',docName(c)),node('p','text',label),
   evidence,node('p','text',anchor),actions);
}
async function trace(id){
 const pending=node('div','waiting','读取本次追踪…');openPanel('回答详情',pending);
 try{
   const t=await api('traces/'+encodeURIComponent(id));
   if(!pending.isConnected)return;
   details.replaceChildren(info('状态',t.outcome),info('服务端耗时',t.durationMillis+' 毫秒'),
   info('推理轮数',t.rounds),info('引用数量',t.citationCount),
   info('命中缓存',t.cached?'是':'否'),info('降级',t.degraded?'是':'否'),
   info('上下文条数',t.contextItemCount),info('追踪编号',id));
   if(t.rewrittenQuestion)details.append(info('改写后',t.rewrittenQuestion));
 }catch(e){pending.replaceWith(node('p','warning',e.message))}
}
// The default launcher can still talk to a pilot that only accepts the original quick vote.
function addRatings(tools,traceId){
 const options = {WRONG:'事实有误',CITATION:'出处不对',PARTIAL:'遗漏信息',OUTDATED:'资料过期',
                  REFUSAL:'不该拒答',INTENT:'理解有误',OTHER:'其他'};
 let saved;
 for (const [title,glyph,positive] of [['有帮助','up',true],['需改进','dislike',false]]) {
   const trigger=btn('',open,'plain rating',glyph,title);
   trigger.setAttribute('aria-pressed','false');
   tools.append(trigger);
   async function save(data,submit){
     if(tools.dataset.sending)return;
     tools.dataset.sending='yes';submit.disabled=true;
     try {
       await api('lab/feedback',{traceId,positive,...data});
       saved={positive,...data};
       tools.querySelectorAll('.rating').forEach(b=>{
         b.classList.toggle('chosen',b===trigger);
         b.setAttribute('aria-pressed',String(b===trigger));
       });
       if(details.contains(submit))box.close();
       notify('反馈已保存，感谢你的评价');
     }catch(error){
       const alert=submit.closest('form')?.querySelector('[role=alert]');
       if(alert)alert.textContent=error.message;else notify(error.message);
     }finally{delete tools.dataset.sending;submit.disabled=false}
   }
   function open(){
     if (!improvementEnabled) return save({note:''},trigger);
     const form=node('form','feedback-sheet');
     const prior=saved?.positive===positive?saved:{};
     let reason=prior.reason;
     const choices=node('div','vote-options');
     const note=node('textarea'),suggestion=node('textarea');
     note.rows=3;note.maxLength=600;note.value=prior.note||'';
     note.placeholder=positive?'哪些细节帮到了你？':'例如，遗漏了套餐生效时间';
     suggestion.rows=4;suggestion.maxLength=2000;suggestion.value=prior.suggestion||'';
     suggestion.placeholder='写下更准确的说法，或提供可以核对的出处';
     form.append(node('p','feedback-intro',positive?'感谢认可。你可以补充有用的细节，帮助我们保留好的回答。':'选一个主要问题，帮助审核人员定位原因。'));
     if(!positive){
       for(const [value,label] of Object.entries(options)){
         const tag=btn(label,()=>{
           reason=reason===value?null:value;
           for(const item of choices.children)item.setAttribute('aria-pressed',String(item.dataset.reason===reason));
         },'vote-option');
         tag.setAttribute('aria-pressed',String(value===reason));
         tag.dataset.reason=value;
         choices.append(tag);
       }
       form.append(choices);
     }
     form.append(field('详细意见（选填）',note));
     if(!positive)form.append(field('建议答案（选填）',suggestion));
     const consent=node('label','feedback-consent');
     const reuse=node('input');reuse.type='checkbox';reuse.checked=!!prior.reuse;
     consent.append(reuse,node('span','','允许将本轮问答和证据经脱敏、人工复核后用于评测和训练。未勾选仅供排查。'));
     const alert=node('div','feedback-alert');alert.setAttribute('role','alert');
     const submit=node('button','primary','提交反馈');submit.type='submit';
     form.append(consent,node('small','','请勿填写电话号码、账号或客户隐私。重新提交会更新本次反馈。'),alert,submit);
     form.onsubmit=e=>{
       e.preventDefault();
       save({reason:reason||null,note:note.value.trim(),suggestion:suggestion.value.trim(),reuse:reuse.checked},submit);
     };
     openPanel(positive?'这条回答有帮助':'这条回答哪里需要改进？',form);
   }
 }
}
function assistant(r){
 const wrap=node('article','assistant'),title=node('div','row'),logo=node('img');
 logo.src='./mark.svg';logo.alt='';title.append(logo,'ReRAG');
 if(r.cached)title.append(node('small','','缓存命中'));
 if(r.degraded)title.append(node('small','','部分能力已降级'));
 wrap.append(title);
 const citations=r.citations||[], answer=r.answer||reasons[r.refusalReason]||'当前资料不足，暂时无法确认。';
 const text=node('div','answer');
 for(const s of answer.split(/(\[\d+\])/)){
    const k=Number(s.match(/^\[(\d+)\]$/)?.[1])-1;
    if(citations[k])text.append(btn(String(k+1),()=>showSource(citations[k],k,null,citations),'marker','','查看引用 '+(k+1)));
    else formatted(text,s);
 }
 wrap.append(text);
 if(r.live)wrap.append(node('div','live-summary',summary(r.live)));
 if(citations.length){
   const sources=node('div','sources');sources.append(node('small','','参考来源 · '+citations.length));
   citations.forEach((c,i)=>{
    const n=btn('',()=>showSource(c,i,null,citations));
    const heading=node('span','row');
    heading.append(node('b','',i+1),node('strong','',docName(c)),icon('right'));
    const preview=c.text.replace(/[*#`]/g,'').replace(/\s+/g,' ').trim();
    n.append(heading,node('small','',[sourceLocation(c),preview].filter(Boolean).join(' · ')));
    sources.append(n);
   });
   wrap.append(sources);
 }else if(r.outcome==='ANSWER_READY')wrap.append(node('small','','历史消息仅保留答复文字，引用原文请重新提问。'));
 const tools=node('div','toolbar');
 tools.append(btn('',async()=>{
    try{await navigator.clipboard.writeText(answer);notify('已复制回答')}
    catch{notify('无法访问剪贴板，请选中文字复制。')}
 },'plain','copy','复制回答'));
 if(r.traceId){
   addRatings(tools,r.traceId);
   tools.append(btn('回答详情',()=>trace(r.traceId),'plain','activity'));
 }
 if(streaming && r.question)tools.append(btn('重新生成',()=>ask(r.question),'plain','rotate'));
 wrap.append(tools);
 return wrap;
}
const log=$('messages');
let historyGeneration=0;
async function restoreTitles(){
 // Only the local index of opaque ids survives a refresh. Reload a limited number of titles.
 for(const id of ids.slice(0,8)){
  if(!online||busy)return;
  if(memory.has(id))continue;
  try{
   const r=await api('conversations/'+encodeURIComponent(id)+'/messages');
   if(!memory.has(id)&&ids.includes(id)){
    const title=r.messages.find(m=>m.role==='USER')?.content?.slice(0,40);
    if(title)memory.set(id,{title});
   }
  }catch{break}
 }
 renderHistory();
}
function renderHistory(){
 const filter=$('filter').value.trim().toLowerCase();
 $('history').replaceChildren();
 if(!online||!ids.length){
   const empty=node('p','empty',online?'暂无对话记录':local?'连接后查看最近对话':'登录后查看最近对话');
   empty.prepend(icon('chat'));$('history').append(empty);return;
 }
 let shown=0;
 ids.forEach((id,i)=>{
   const title=memory.get(id)?.title||'历史对话 '+(ids.length-i);
   if(filter&&!title.toLowerCase().includes(filter))return;
   shown++;
   const holder=node('div','listrow'+(current===id?' active':''));
   const remove=btn('',()=>{
     if(busy)return notify('请等待本轮回答完成。');
     ids=ids.filter(x=>x!==id);keepIds();memory.delete(id);
     if(id===current)newChat();else renderHistory();
     notify('已从本机侧栏移除，服务端记录仍保留。');
   },'plain','close','从本机侧栏移除');
   holder.append(icon('chat'),btn(title,()=>resume(id),'','',title),remove);$('history').append(holder);
 });
 if(!shown)$('history').append(node('p','empty','没有找到对话'));
}
$('find').onclick=()=>{
 const f=$('filter');f.hidden=!f.hidden;f.value='';if(!f.hidden)f.focus();renderHistory();
};
$('filter').oninput=renderHistory;
$('guide').onclick=()=>openPanel('使用帮助',
 node('h3','','从一个具体问题开始'),
 node('p','text','试试输入术语，或从课程知识库选择章节。点击推荐问题可先编辑，再发送。'),
 node('h3','','核对每一条引用'),
 node('p','text','点击回答里的数字或来源名称查看原文。需要比较搜索结果时，打开检索测试。'),
 node('h3','','快捷键'),info('发送问题','Enter'),info('换行','Shift + Enter'),info('新建对话','Alt + N'),
 info('搜索最近对话','Ctrl / ⌘ + K'),info('回到输入框','/'),info('关闭侧栏或面板','Esc'));
function scrollEnd(){ $('scroll').scrollTop=$('scroll').scrollHeight }
function view(id){
 current=id;$('page').classList.toggle('welcome',!id);hideMenu();
 $('viewTitle').textContent=id?'课程对话':'知识问答';
 if(!id)$('page').scrollTop=0;
}
function fill(q){
 $('q').value=q;$('q').oninput();$('q').focus();$('q').setSelectionRange(q.length,q.length);
}
function newChat(){
 if(busy)return notify('请等待本轮回答完成。');
 historyGeneration++;view('');log.replaceChildren();renderHistory();fill('');
}
$('new').onclick=newChat;
document.addEventListener('keydown',e=>{
 if(e.altKey&&e.code==='KeyN'&&!box.open){e.preventDefault();newChat()}
 if(e.key==='Escape')hideMenu();
 if(box.open || e.isComposing) return;
 if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='k'){
   e.preventDefault();
   document.body.classList.remove('collapsed');
   if(media.matches)document.body.classList.add('mobile');
   menuState();
   if($('filter').hidden)$('find').click();
   $('filter').select();
 }
 if(e.key==='/' && !e.target.closest('textarea,input,select')){
   e.preventDefault();hideMenu();$('q').focus();
 }
});
async function resume(id){
 if(busy||!ready())return;
 const version=++historyGeneration;hideMenu();
 try {
  // Reauthorize every resume, even when this tab still has a copy of an earlier answer.
  const {messages,truncated}=await api('conversations/'+encodeURIComponent(id)+'/messages');
  if(version!==historyGeneration)return;
  const entries=messages.map(m=>m.role==='USER'?{question:m.content}:{...m,answer:m.content});
  memory.set(id,{title:entries[0]?.question?.slice(0,40)||'课程对话',entries});
  if(truncated)notify('记录过长，当前仅展示早期消息。');
  view(id);log.replaceChildren();
  for(const m of memory.get(id).entries)log.append('question'in m?node('div','user',m.question):assistant(m));
  renderHistory();fill('');scrollEnd();
 }catch(e){notify(e.message)}
}
const ideas=[
 ['概念解析','idea','HyDE 为什么要先生成一段假设性答案？'],
 ['策略对比','compare','Self-RAG 和 CRAG 的评估时机有什么不同？'],
 ['代码实践','code','如何用 Java 实现一个基础的 RAG 问答流程？'],
 ['检索原理','search','基础篇中，哪种检索方式擅长匹配专有名词？'],
 ['评估指标','activity','如何衡量正确来源的排名？'],
 ['实战配置','code','Stage 4 配置中限制循环次数的 YAML 字段和值是什么？'],
 ['架构设计','layers','第二阶段设计里精排服务故障后保留哪份排序？'],
 ['多轮检索','rotate','Self-RAG 的重试顺序是什么？'],
 ['查询优化','bolt','比较型问题需要怎样处理？']
];
let group=0;
function cards(){
 const list=$('cards');list.replaceChildren();
 for(const [tag,glyph,prompt] of ideas.slice(group,group+3)){
   const card=btn('',()=>fill(prompt),'card');
   const row=node('span','row'),pic=node('span'),arrow=node('span');
   pic.append(icon(glyph));arrow.append(icon('external'));row.append(pic,tag,arrow);
   card.append(row,node('span','prompt',prompt));list.append(card);
 }
}
$('rotate').onclick=()=>{group=(group+3)%ideas.length;cards()};
$('q').oninput=()=>{
 const n=$('q').value.length;
 $('limit').hidden=n<1600;$('limit').textContent=n+'/2000';
};
$('q').onkeydown=e=>{
 if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing&&e.keyCode!==229){
  e.preventDefault();if(!busy)$('composer').requestSubmit();
 }
};
let resumeAt = 0;
function waitForAdmission(button,seconds) {
  resumeAt = Date.now()+seconds*1000;
  const label = button.textContent;
  const refresh = () => {
    const left = Math.ceil((resumeAt-Date.now())/1000);
    button.disabled = left>0;
    button.textContent = left>0 ? left+' 秒后重试' : label;
    if (left>0) setTimeout(refresh, 500);
    else if (!left && !busy) $('send').disabled=false;
  };
  refresh();
}
async function ask(question,requestId=crypto.randomUUID(),retryNode=null){
 if(busy||!ready())return;
 if(Date.now()<resumeAt){ $('q').focus();return }
 if(!question){$('q').focus();return}
 busy=true;historyGeneration++;
 $('depth').disabled=true;
 $('send').disabled=$('strategy').disabled=$('settings').disabled=$('new').disabled=true;
 const previous=current;
 $('q').value='';$('q').oninput();
 retryNode?.remove();
 const row=node('div','user',question),pending=node('article','live-pending');
 const controller=new AbortController(),began=Date.now(),progress=node('strong','','正在准备回答');
 const clock=node('span','live-clock'),steps=node('div','live-steps'),partial=node('div','answer');
 progress.setAttribute('role','status');
 let streamId='',stage='';
 const cancel=btn(streaming?'停止生成':'停止等待',()=>{
    if(streamId)void api('answers/cancel',{id:streamId}).catch(()=>{});
    controller.abort();
 },'secondary','close');
 const header=node('div','live-head');
 header.append(icon('spark'),progress,clock,cancel);
 pending.append(header,steps,partial);
 const tick=setInterval(()=>{clock.textContent=((Date.now()-began)/1000).toFixed(1)+' s'},200);
 const live=streaming?{mode:$('depth').value,event:(type,data)=>{
   if(type==='open')streamId=data.id;
   if(type==='stage'&&stage!==data.stage){
     stage=data.stage;
     if(stage==='recovering')streamId='';
     progress.textContent=stageLabel[stage];
     if(['retrieve','reflect','thinking','verify'].includes(stage)){
       steps.append(node('span','',stageLabel[stage]));
       if(steps.children.length>4)steps.firstChild.remove();
     }
   }
   if(type==='delta')partial.append(document.createTextNode(data.text));
   scrollEnd();
 }}:null;
 log.querySelectorAll('.warning').forEach(n=>n.remove());
 $('page').classList.remove('welcome');log.append(row,pending);scrollEnd();
 try{
    if(!current){
      const chat=await api('conversations',{title:Array.from(question.replace(/\s+/g,' ')).slice(0,120).join('')},false,controller.signal);
      view(chat.conversationId);
      memory.set(current,{title:question.slice(0,45),entries:[]});
    }
    const r=await api(live?'answers/stream':'answers',{question,conversationId:current,requestId,dimensions:{}},true,controller.signal,live);
    r.question=question;
    memory.get(current).entries.push({question},r);
    ids=[current,...ids.filter(id=>id!==current)].slice(0,24);keepIds();renderHistory();
    pending.replaceWith(assistant(r));scrollEnd();
 }catch(err){
    pending.remove();row.remove();
    const warning=node('div','warning',controller.signal.aborted?'已停止显示。提交完成的回答可在会话中查看。 ':err.message+' ');
    const failedId=current;
    const retry=btn('重试',()=>{
      if(current===failedId&&!busy)ask(question,live&&live.mode!==$('depth').value?crypto.randomUUID():requestId,warning);
    },'secondary','rotate');
    warning.append(retry);
    log.append(warning);scrollEnd();
    if(err.retrySeconds)waitForAdmission(retry,err.retrySeconds);
    if(!$('q').value)fill(question);
    if(!previous&&!current)$('viewTitle').textContent='未连接';
 }finally{
    clearInterval(tick);busy=false;$('depth').disabled=false;
    $('send').disabled=Date.now()<resumeAt;
    $('strategy').disabled=$('settings').disabled=$('new').disabled=false;
 }
}
$('composer').onsubmit=e=>{e.preventDefault();ask($('q').value.trim())};
cards();renderHistory();
if(local)connect().catch(e=>notify(e.message));
else {
 status('signin','登录');$('account').textContent='登录工作台';$('role').textContent='课程用户';$('health').title='登录课程知识库';
 void restoreAccount();
}
// The telecom demo shares this page's authenticated session. Never expose its token to a second origin.
$('telecom').onclick=()=>{
 if(!online)return profile();
 const scenes=[['SHOP','营业厅','银杏卡营业厅续费月租多少？'],['FIELD','宽带装维','星河宽带移机需要什么材料？'],['NETWORK','网络运维','青石汇聚环主路由抖动报谁，多久销障？']];
 const root=node('section','tel-desk'),tabs=node('div','tel-tabs'),input=node('textarea'),result=node('div','tel-results');
 const intro=node('p','text','查阅合成业务手册，核对适用对象和原文依据。请勿输入真实客户信息。');
 const presets={
   SHOP:['S100','银杏卡营业厅续费月租多少，当前订单状态如何？'],
   FIELD:['F100','海棠宽带城区报修多久回电，当前工单进度如何？'],
   NETWORK:['N100','青石汇聚环主路由抖动报谁，当前工单状态如何？']
 };
 const tools=node('div','tel-case'),ticket=node('input');
 ticket.placeholder='合成单号（可选）';ticket.maxLength=4;ticket.setAttribute('aria-label','合成单号');
 ticket.autocomplete='off';
 const sample=btn('载入示例',()=>{
   reset();[ticket.value,input.value]=presets[scene];
 });
 const chat=btn('去普通问答联查',()=>{
   const [code,prompt]=presets[scene];
   box.close();
   fill(prompt.replace('当前订单','当前工单').replace('当前工单','当前工单'+code+'的'));
 });
 tools.append(ticket,sample,chat);
 let scene,request;
 input.maxLength=320; input.rows=3; input.setAttribute('aria-label','业务问题');
 result.setAttribute('aria-live','polite');
 const method=node('select');
 method.setAttribute('aria-label','排序策略');
 for(const [value,label] of [['MMR','多样性重排 · 基线'],['HARD','困难负例 · 实验'],['RANDOM','随机负例 · 实验']]){
   const option=node('option','',label);option.value=value;method.append(option);
 }
 const reset=()=>{request?.abort();submit.disabled=false;result.replaceChildren()};
 method.onchange=reset;input.oninput=reset;ticket.oninput=reset;
 const submit=btn('查找依据',search,'primary','search');
 function choose(id,q){
   request?.abort();scene=id;input.value=q;ticket.value='';
   sample.textContent='体验联查 · '+presets[scene][0];
   result.replaceChildren();submit.disabled=false;
   for(const tab of tabs.children)tab.setAttribute('aria-pressed',String(tab.dataset.scene===id));
 }
 for(const [id,label,q] of scenes){
   const tab=btn(label,()=>choose(id,q));tab.dataset.scene=id;tabs.append(tab);
 }
 choose(scenes[0][0],scenes[0][2]);
 async function search(){
   const question=input.value.trim();
   if(!question)return input.focus();
   const code=ticket.value.trim().toUpperCase();
   if(code&&!/^[SFN][0-9]{3}$/.test(code)){
     result.replaceChildren(node('p','warning','请输入一位 S、F 或 N 和三位数字，或留空只查手册。'));return;
   }
   const pending=request=new AbortController();
   result.replaceChildren(node('p','text','正在查找适用条款…'));submit.disabled=true;
   try{
     const data=await api('telecom/search',{scene,question,method:method.value,ticket:code||undefined},false,pending.signal);
     if(pending.signal.aborted)return;
     const best=data.rankings[0];
     result.replaceChildren(node('small','',best.method+' · '+data.ms+' ms · 手册 '+data.version.slice(0,8)));
     if(data.status){
       const status=data.status,card=node('section','tel-current');
       if(!status.sqlRevision||status.outcome==='CANCELLED')card.classList.add('attention');
       card.append(node('b','',code?'业务进度 · '+code:'业务进度'),node('p','',status.message));
       if(status.sqlRevision){
         const at=status.observedAt?new Date(status.observedAt*1000).toLocaleString():'';
         const sources='业务库 v'+status.sqlRevision+(at?' · 调度 v'+status.dispatchRevision+' · 查询于 '+at:'');
         card.append(node('small','',sources));
       }
       result.append(card);
     }
     const decision=data.answer;
     const messages={STATUS_ONLY:'查看上方进度。还可以询问资费、回电时限或销障条件。',CLARIFY_OBJECT:'请明确一个套餐、小区或站点。',CLARIFY_SCOPE:'请补充渠道、业务类型或主备线路，每次查询一个对象。',WRONG_SCENE:'请选择匹配的业务场景。',NOT_SUPPORTED:'超出手册支持范围，请联系业务人员确认。'};
     const proof=node('section','tel-proof');
     proof.append(node('b','',decision.outcome==='VERIFIED'?'手册规则 · '+decision.subject:decision.outcome==='STATUS_ONLY'?'未请求手册字段':'需要进一步确认'));
     if(decision.outcome==='VERIFIED'){
       for(const fact of decision.claims)proof.append(node('p','',fact.field+' · '+fact.quote+'  ['+fact.source+']'));
       if(decision.supplemental.length)proof.append(node('small','','同一对象补查原句 '+decision.supplemental.join('、')));
     }else proof.append(node('p','',messages[decision.outcome]||'没有足够的依据，暂不作答。'));
     result.append(proof,node('small','','以下为检索候选，可能包含不适用的条款'));
     for(const hit of best.hits){
       const item=node('article');
       item.append(node('small','',hit.id+'  /  '+hit.title),node('p','',hit.quote));result.append(item);
     }
   }catch(error){if(!pending.signal.aborted)result.replaceChildren(node('p','warning',error.message))}
   finally{if(!pending.signal.aborted)submit.disabled=false}
 }
 root.append(intro,tabs,input,tools,method,submit,result);
 box.addEventListener('close',()=>request?.abort(),{once:true});openPanel('运营商业务台',root);
};
