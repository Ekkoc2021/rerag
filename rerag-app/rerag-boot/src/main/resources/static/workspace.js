'use strict';
const $ = id => document.getElementById(id);
const local = document.querySelector('[name="rerag-access"]').content === 'local';
// The learner proxy never forwards admin credentials. Use the separate, direct SSH endpoint.
if(local)$('adminLink').href='http://127.0.0.1:18080/admin/index.html';
const paths = {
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

const titles = {
 ch00:'学习指引与验收标准', ch01:'项目概述与阶段目标', ch02:'RAG 基础概念', ch03:'整体架构设计',
 ch04:'基础 RAG 设计', ch05:'基础 RAG · Java 实战', ch07:'混合检索与优化设计',ch08:'检索优化 · Java 实战',
 ch10:'高级 RAG 架构设计',ch11:'高级策略 · Java 实战',ch13:'Agentic RAG 设计',ch14:'Agentic RAG · Java 实战',
 ch16:'项目介绍与简历模板',ch17:'面试题库'
};
const strategies={RERAG:'ReRAG',NAIVE:'Naive',ADVANCED:'Advanced',SELF_RAG:'Self-RAG',CRAG:'CRAG',ADAPTIVE:'Adaptive',AGENTIC:'Agentic'};
const expansions={NONE:'默认',AUTO:'自动识别意图',REWRITE:'查询改写',HYDE:'HyDE 假设答案',MULTI_QUERY:'多查询扩展'};
const engines={ELASTICSEARCH:'Elasticsearch',MILVUS:'Milvus'};
const reasons={NO_EVIDENCE:'没有找到足够的相关资料。试试补充具体章节或术语。',VERIFICATION_FAILED:'回答未通过引用或数值核验。可在检索测试中核对原文。',CONFLICT:'资料之间存在冲突，暂时无法给出确定答案。',GENERATION_REFUSED:'现有资料不足以可靠回答这个问题。',GENERATION_UNAVAILABLE:'生成服务暂时不可用，请稍后重试。'};
let token='',docs=[],online=false,busy=false,current='',expansion='NONE',engine='ELASTICSEARCH';
let actor='learner';
let signedIn=false;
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
const hideMenu=()=>document.body.classList.remove('mobile');
$('shade').onclick=$('closeNav').onclick=hideMenu;
$('nav').onclick=()=>document.body.classList.toggle(media.matches?'mobile':'collapsed');
media.onchange=hideMenu;
const box=$('drawer'),details=$('details');
function openPanel(title,...nodes) {
 hideMenu();$('dialogTitle').textContent=title;details.replaceChildren(...nodes);
 if(!box.open)box.showModal();box.scrollTop=0;
}
$('close').onclick=()=>box.close();
box.onclick=e=>{if(e.target===box&&e.clientX<box.getBoundingClientRect().left)box.close()};
function status(state,text) {
 $('health').className='status '+state;$('health').lastElementChild.textContent=text;
}
async function api(path,body,options=false,signal=null) {
 const headers={'Content-Type':'application/json','X-Rerag-UI':'course'};
 if(!local){headers.Authorization='Bearer '+token;headers['X-User-Id']=actor}
 if(options){
   headers['X-Rerag-Strategy']=$('strategy').value;
   headers['X-Rerag-Expansion']=expansion;
   headers['X-Rerag-Backend']=engine;
 }
 let response;
 try {
  response=await fetch('./api/v1/'+path,{method:body?'POST':'GET',headers,
    cache:'no-store',redirect:'error',body:body&&JSON.stringify(body),signal:signal?AbortSignal.any([signal,AbortSignal.timeout(155000)]):AbortSignal.timeout(155000)});
 } catch {
  if(signal?.aborted) throw Error('已停止等待。服务端可能仍在处理本次请求。');
  throw Error('连接中断或请求超时。请检查小主机和 SSH 转发。');
 }
 if(!response.ok){
   if(response.status===401){
     if(signedIn&&!local)endSession();
     token='';online=false;status('failed',local?'登录已失效':'请登录')}
   throw Error(({400:'请检查问题内容和检索设置。',401:local?'学习者身份失效，请重新启动工作台。':'账号或令牌无效，请重新登录。',403:'当前身份没有访问权限。',404:'没有找到这条记录。',409:'知识版本或请求状态发生变化，请刷新后重试。',429:'请求较多，请稍后再试。',502:'无法连接小主机，请重新启动工作台。',503:'服务暂时不可用，请检查模型或向量版本。'})[response.status]||'请求未完成，HTTP '+response.status);
 }
 return response.json();
}
async function connect() {
 if(!local&&!token){status('','请登录');return false}
 status('','连接中');
 try{
   const r=await api('knowledge-bases/course/documents');
   docs=r.documents.sort((a,b)=>a.documentId.localeCompare(b.documentId));
   $('count').textContent=docs.length;
   $('subtitle').textContent=docs.length?'基于 '+docs.length+' 篇 RAG 课程文档，为你解答并标注原文出处':'课程知识库暂时没有已发布的文档';
   const initial=!online;
   if(initial&&!local){
     signedIn=true;
     loadHistoryIndex();
     $('role').textContent=actor;
     $('account').textContent='课程用户';
   }
   online=true;status('online','服务在线');renderHistory();
   if(initial)restoreTitles();
   return true;
 }catch(e){
   if(signedIn&&!local)endSession();
   online=false;
   status('failed',local?'连接失败':'请登录');
   throw e;
 }
}
function profile(){
 if(local||online){
   const hint=node('p','text',local?'通过本机 SSH 通道使用课程学习者身份。关闭启动终端会断开连接。知识运营和运行控制台需要各自的角色令牌。':'课程令牌只在当前页面内存中使用，刷新或退出后需要重新登录。');
   const action=local?btn('重新连接',refresh,'secondary','rotate'):btn('退出登录',endSession,'secondary');
   openPanel('当前身份',info('账号',actor),info('当前工作台','课程知识库'),info('连接方式',local?'本机 SSH 转发':'课程访问令牌'),hint,action);
   return;
 }
 const username=node('input');username.value=actor;username.required=true;username.maxLength=64;username.autocomplete='off';
 const pwd=node('input');pwd.type='password';pwd.autocomplete='off';pwd.required=true;
 const form=node('form'),msg=node('p','warning');msg.hidden=true;
 const login=node('button','primary','登录');login.type='submit';
 form.append(node('p','text','请使用有 course 查阅权限的账号。不要填写模型 API Key 或小主机密码。'),field('账号',username),field('访问令牌',pwd),msg,login);
 form.onsubmit=async e=>{
   e.preventDefault();login.disabled=true;actor=username.value.trim();token=pwd.value.trim();pwd.value='';
   try{if(await connect())box.close()}
   catch(err){token='';msg.hidden=false;msg.textContent=err.message}
   finally{login.disabled=false}
 };
 openPanel('登录课程知识库',form);pwd.focus();
}
async function refresh(){
 if(!local&&!token)return profile();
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
 openPanel('检索设置',field('问答策略',a),field('查询扩展',b),field('检索后端',c),
  node('p','text','设置对下一条问题生效。默认 ReRAG 会按证据缺口补查。Milvus 依赖已同步的向量版本。'),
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
 const id=c.chunkId.split(':')[0];return titles[id]||id;
}
function showSource(c,i,back){
 const id=c.chunkId.split(':')[0];
 const anchor=c.sourceAnchor||'';
 openPanel('引用原文 '+(i+1),node('h3','',docName(c)),node('p','text',id+' · v'+c.documentVersion),
    node('div','evidence',c.text),node('p','text',anchor.replaceAll('/',' / ')),
    ...(back?[btn('返回排名',back,'secondary')]:[]));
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
    if(citations[k])text.append(btn(String(k+1),()=>showSource(citations[k],k),'marker','','查看引用 '+(k+1)));
    else text.append(s);
 }
 wrap.append(text);
 if(citations.length){
   const sources=node('div','sources');
   citations.forEach((c,i)=>{
    const n=btn(docName(c),()=>showSource(c,i));n.prepend(node('span','',i+1));sources.append(n);
   });
   wrap.append(sources);
 }else if(r.outcome==='ANSWER_READY')wrap.append(node('small','','历史消息仅保留答复文字，引用原文请重新提问。'));
 const tools=node('div','toolbar');
 tools.append(btn('',async()=>{
    try{await navigator.clipboard.writeText(answer);notify('已复制回答')}
    catch{notify('无法访问剪贴板，请选中文字复制。')}
 },'plain','copy','复制回答'));
 if(r.traceId){
   for(const [label,key,positive] of [['有帮助','up',true],['需改进','dislike',false]]){
     const b=btn('',async()=>{
        try{
          await api('lab/feedback',{traceId:r.traceId,positive,note:''});
          tools.querySelectorAll('.rating').forEach(el=>el.classList.toggle('chosen',el===b));
          notify('反馈已保存');
        }catch(e){notify(e.message)}
     },'plain rating',key,label);tools.append(b);
   }
   tools.append(btn('回答详情',()=>trace(r.traceId),'plain','activity'));
 }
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
 if(!online||!ids.length){$('history').append(node('p','empty',online?'还没有对话记录':'登录后查看最近对话'));return}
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
   holder.append(btn(title,()=>resume(id),'','',title),remove);$('history').append(holder);
 });
 if(!shown)$('history').append(node('p','empty','没有找到对话'));
}
$('find').onclick=()=>{
 const f=$('filter');f.hidden=!f.hidden;f.value='';if(!f.hidden)f.focus();renderHistory();
};
$('filter').oninput=renderHistory;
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
 ['概念解析','idea','按基础篇，HyDE 用什么内容做向量检索？'],
 ['策略对比','compare','高级架构篇里，Self-RAG 与 CRAG 的评估时机有何不同？'],
 ['代码实践','code','第一阶段 Java 示例将评估报告写入哪个目录？'],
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
async function ask(question,requestId=crypto.randomUUID(),retryNode=null){
 if(busy||!ready())return;
 if(!question){$('q').focus();return}
 busy=true;historyGeneration++;
 $('send').disabled=$('strategy').disabled=$('settings').disabled=$('new').disabled=true;
 const previous=current;
 $('q').value='';$('q').oninput();
 retryNode?.remove();
 const row=node('div','user',question),pending=node('div','waiting','正在查找资料并核对引用…');
 const controller=new AbortController(),began=Date.now(),progress=node('span','','正在查找资料并核对引用…');
 const cancel=btn('停止等待',()=>controller.abort(),'secondary','close');
 pending.replaceChildren(progress,cancel);
 const tick=setInterval(()=>{
   const elapsed=Math.floor((Date.now()-began)/1000);
   if(elapsed>=5)progress.textContent='仍在等待服务返回 · '+elapsed+' 秒';
 },1000);
 log.querySelectorAll('.warning').forEach(n=>n.remove());
 $('page').classList.remove('welcome');log.append(row,pending);scrollEnd();
 try{
    if(!current){
      const chat=await api('conversations',{title:Array.from(question.replace(/\s+/g,' ')).slice(0,120).join('')},false,controller.signal);
      view(chat.conversationId);
      memory.set(current,{title:question.slice(0,45),entries:[]});
    }
    const r=await api('answers',{question,conversationId:current,requestId,dimensions:{}},true,controller.signal);
    memory.get(current).entries.push({question},r);
    ids=[current,...ids.filter(id=>id!==current)].slice(0,24);keepIds();renderHistory();
    pending.replaceWith(assistant(r));scrollEnd();
 }catch(err){
    pending.remove();row.remove();
    const warning=node('div','warning',err.message+' ');
    const failedId=current;
    warning.append(btn('重试',()=>{
      if(current===failedId&&!busy)ask(question,requestId,warning);
    },'secondary','rotate'));
    log.append(warning);scrollEnd();
    if(!$('q').value)fill(question);
    if(!previous&&!current)$('viewTitle').textContent='未连接';
 }finally{
    clearInterval(tick);busy=false;
    $('send').disabled=$('strategy').disabled=$('settings').disabled=$('new').disabled=false;
 }
}
$('composer').onsubmit=e=>{e.preventDefault();ask($('q').value.trim())};
cards();renderHistory();
if(local)connect().catch(e=>notify(e.message));
else {status('','请登录');$('account').textContent='课程学习者';profile()}
