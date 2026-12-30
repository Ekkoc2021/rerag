"""Build a self-contained local teaching chart from the pressure archive, with no network or packages."""
import json
from pathlib import Path

from stability import summarize

ROOT = Path(__file__).resolve().parents[2] / "evaluation" / "lab" / "reports" / "s16"
LABELS = {
    "retail-burst": ("零售 · 16 并发突发", "4 个 429 很快返回。比较全部请求与有效回答的吞吐差异。"),
    "retail-miss": ("零售 · 未命中", "四道零售题，维度有效，每次变更查询时点。"),
    "retail-hit": ("零售 · 热缓存", "预热与命中分档展示。热缓存组持续不到一秒，不能推断长期容量。"),
    "fresh": ("课程 · 新生成", "课程问题不带业务维度。每次走真实生成。"),
    "cached": ("对照 · 缓存绕过", "相同时点重复发送，业务维度为空。HTTP 200，但未满足命中要求。"),
    "hot": ("对照 · 维度错配", "给课程问题加了零售条件，四题预热全部拒答。"),
    "fallback": ("故障 · 首轮备用", "主模型不可达，备用接管。六次校验失败，两次公开标记不符。"),
    "fallback-v22": ("故障 · 修正后备用", "备用回答全部带引用和降级标记。重复发送也没有命中缓存。"),
    "unavailable": ("故障 · 无可用模型", "主模型断开，备用关闭。五次 503 是本次演练的预期行为。"),
    "probe": ("课程 · 发压前预检", "四道课程题，单线程预检。"),
}


def groups():
    for filename, (label, note) in LABELS.items():
        lines = (ROOT / (filename + ".jsonl")).read_text(encoding="utf-8-sig").splitlines()
        stream = iter(map(json.loads, lines))
        for header in stream:
            rows = [next(stream) for _ in range(header["n"])]
            stats = summarize(header, rows)
            points = [[r["i"], r["case"], r["startMs"], r["ms"], r["http"], r.get("cached"),
                       r.get("degraded"), r.get("failure"), r.get("outcome")] for r in rows]
            yield {"file": filename, "label": label, "note": note, "stats": stats, "rows": points}


PAGE = """<!doctype html>
<html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
<title>ReRAG · 压测实验室</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#f4f6f6;color:#192f39;font:15px/1.65 system-ui,sans-serif}
main{max-width:1080px;margin:auto;padding:32px 20px}header,nav,footer,.line{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
h1{font-size:clamp(24px,4vw,34px);margin:4px 0}h2{margin:0;font-size:18px}small,footer,p{color:#50646c}
strong,a{color:#0a675c}select,button{font:inherit;border:1px solid #c6d3d3;padding:6px 12px;border-radius:8px;background:white;color:inherit;max-width:100%}
button{cursor:pointer;margin:3px}button[aria-pressed=true]{background:#153f48;color:white}
section{background:white;border:1px solid #dfe7e7;border-radius:14px;padding:20px;margin:17px 0}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:14px;padding:17px 0;border-bottom:1px solid #e8eeee}
.grid b{font-size:22px;display:block;font-variant-numeric:tabular-nums}
.chart{overflow:auto;margin:12px 0}svg{width:100%;min-width:570px;display:block}text{font:13px system-ui;fill:#50646c}
rect{cursor:pointer}rect:hover,rect:focus{stroke:#162e35;stroke-width:2;outline:none}
#detail{padding:10px;background:#eef4f4;border-radius:8px;font-variant-numeric:tabular-nums}
i{display:inline-block;width:10px;height:10px;border-radius:2px;margin:0 4px 0 10px}
table{border-collapse:collapse;width:100%;white-space:nowrap;text-align:right;font-variant-numeric:tabular-nums}
th,td{padding:8px 12px;border-bottom:1px solid #e3eaea}th:first-child,td:first-child{text-align:left}
tr.current{background:#e4f2ed}footer{font-size:13px}
</style>
<main>
<header><div><strong>ReRAG　/　第 16 阶段</strong><h1>每个请求花了多长时间？</h1></div><small id="total"></small></header>
<section>
<nav><select id="pick" aria-label="实验场景"></select><div id="levels"></div></nav>
<p id="note"></p><div id="stats" class="grid"></div>
<div class="line" style="margin-top:18px"><h2>请求时间线</h2><small><i style="background:#138272"></i>通过<i style="background:#3465ab"></i>降级通过<i style="background:#c4512b"></i>未满足路径或答案要求</small></div>
<small>横轴为距本组启动的毫秒数，条形长度为耗时。悬停、点按或用 Tab 键查看单条结果。</small>
<div class="chart"><svg id="plot" role="group" aria-label="每个请求的起点与耗时"></svg></div>
<div id="detail" aria-live="polite"></div>
</section>
<section><h2>同场景各档对比</h2><div class="chart"><table><thead><tr>
<th>组别</th><th>有效 / 样本</th><th>命中</th><th>降级</th><th>P50</th><th>P95</th><th>最长</th><th>有效回答/秒</th>
</tr></thead><tbody id="compare"></tbody></table></div>
<small>有效表示满足该组设定的来源、关键词和路径检查。百分位包含失败请求。每档持续时间有限，短时吞吐只代表当前实验。</small></section>
<footer><span id="stamp"></span><a id="raw">逐请求原始记录</a></footer></main>
<script>
const groups=__DATA__, el=id=>document.getElementById(id), pick=el('pick')
const format=n=>n.toLocaleString('zh-CN',{maximumFractionDigits:2})
const nameOf=g=>g.stats.mode==='warmup'?'预热':g.stats.concurrency+' 并发'
const add=(parent,tag,text)=>{
  const node=document.createElement(tag)
  if(text!==undefined)node.textContent=text
  parent.append(node)
  return node
}
function svg(tag,attr,content){
  const n=document.createElementNS('http://www.w3.org/2000/svg',tag)
  for(const key in attr)n.setAttribute(key,attr[key])
  if(content!==undefined)n.textContent=content
  el('plot').append(n)
  return n
}
function draw(g){
  const s=g.stats, choices=groups.filter(x=>x.file===g.file)
  for(const id of ['levels','stats','plot','compare'])el(id).replaceChildren()
  el('note').textContent=g.note
  el('raw').href=g.file+'.jsonl'
  el('stamp').textContent=s.startUtc.slice(0,19).replace('T',' ')+' UTC　·　'+s.path+'　·　'+s.agent
  for(const item of choices){
    const b=add(el('levels'),'button',nameOf(item))
    b.setAttribute('aria-pressed',String(item===g))
    b.onclick=()=>draw(item)
    const r=add(el('compare'),'tr'), t=item.stats
    if(item===g)r.className='current'
    for(const c of [nameOf(item),t.ok+' / '+t.n,t.cached,t.degraded,format(t.p50),format(t.p95),format(t.max),t.goodPerSec])add(r,'td',c)
  }
  for(const [k,v] of [['有效 / 样本',s.ok+' / '+s.n],['P95 · 毫秒',format(s.p95)],['组耗时 · 秒',s.wallSec],['请求/秒',s.requestsPerSec],['有效回答/秒',s.goodPerSec]]){
    const box=add(el('stats'),'div')
    add(box,'small',k);add(box,'b',v)
  }
  const h=g.rows.length*21+34, scale=810/(1000*s.wallSec)
  el('plot').setAttribute('viewBox','0 0 940 '+h)
  for(let j=0;j<=5;j++){
    const x=84+j*162
    svg('line',{x1:x,y1:24,x2:x,y2:h,stroke:'#e1e7e9'})
    svg('text',{x,y:16,'text-anchor':'middle'},format(s.wallSec*200*j))
  }
  for(const [i,id,start,duration,http,cached,degraded,failure,outcome] of g.rows){
    const y=29+i*21
    const msg=['#'+i,id,'HTTP '+http,format(duration)+' ms',outcome,cached?'命中缓存':'',degraded?'已降级':'',failure||'检查通过'].filter(Boolean).join(' · ')
    const describe=()=>el('detail').textContent=msg
    if(!i)describe()
    svg('text',{x:0,y:y+12},'#'+i+' '+id)
    const bar=svg('rect',{x:84+start*scale,y,width:Math.max(1,duration*scale),height:14,rx:3,fill:failure?'#c4512b':degraded?'#3465ab':'#138272',tabindex:0,'aria-label':msg})
    bar.onfocus=bar.onmouseenter=bar.onclick=describe
  }
}
for(const [file,label] of new Map(groups.map(g=>[g.file,g.label])))add(pick,'option',label).value=file
el('total').textContent=pick.length+' 组实验 · '+groups.length+' 个批次 · '+groups.reduce((n,g)=>n+g.rows.length,0)+' 条样本'
pick.onchange=()=>draw(groups.filter(g=>g.file===pick.value).at(-1))
pick.onchange()
</script></html>
"""


if __name__ == "__main__":
    payload = json.dumps(list(groups()), separators=(",",":"), ensure_ascii=False).replace("<", "\\u003c")
    (ROOT / "pressure.html").write_text(PAGE.replace("__DATA__",payload), encoding="utf-8", newline="\n")
