// Build a self-contained, offline reader from the chapter diagrams. Run from the repo root.
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { chromium } = require('../rerag-admin/node_modules/playwright-core');

const root = path.resolve('docs/rag-lab');
const output = path.join(root, 'atlas.html');
const [chrome, mermaidBundle] = process.argv.slice(2);
const escapeHtml = value => value.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');

function chapters() {
  return Array.from({ length: 18 }, (_, n) => {
    const id = String(n + 1).padStart(2, '0');
    const source = fs.readFileSync(path.join(root, id + '.md'), 'utf8');
    const title = escapeHtml(source.split(/\r?\n/)[0].slice(2));
    const graphs = [...source.matchAll(/^\x60{3}mermaid\r?\n([\s\S]*?)^\x60{3}/gm)].map(m => m[1]);
    if (graphs.length !== 2) throw Error('Expected a pair of diagrams in ' + id);
    return { id, title, graphs };
  });
}

function layout(nav, pages) {
  return `<!doctype html>
<html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>ReRAG · 18 课图解</title>
<style>
*{box-sizing:border-box}body{margin:0;display:grid;grid-template-columns:308px minmax(0,1fr);background:#f2f5f7;color:#162e40;font:16px/1.65 system-ui,"Microsoft YaHei",sans-serif}
aside{position:sticky;top:0;height:100vh;overflow:auto;background:#122f3d;padding:24px 14px;color:#fff}a{color:#00695c}
nav a{display:block;color:#cfe5eb;text-decoration:none;font-size:14px;padding:8px;border-radius:6px}
nav a:hover,nav a[aria-current]{background:#235666;color:white}strong{display:block;letter-spacing:2px;margin:0 8px 18px}
main{padding:clamp(14px,3vw,48px)}h1{font-size:clamp(22px,3vw,34px);line-height:1.35;margin:12px 0 20px}
h2{margin:0;font-size:16px;color:#176555}figure{margin:16px 0;background:white;border:1px solid #d4e1e7;border-radius:14px;padding:16px}
.pan{overflow:auto;padding:16px 0}figure svg{display:block;margin:auto}small{color:#50687b}button,select{font:inherit;border:1px solid #adc6cc;padding:5px 12px;background:white;color:#103b4a;border-radius:6px;max-width:100%}
button:enabled{cursor:pointer}button:disabled{opacity:.45}select{display:none}
@media(max-width:800px){body{display:block}aside{display:none}select{display:block;margin:0 0 18px}figure{padding:10px}}
h2 button{float:right;font-size:13px;padding:3px 8px}
@media(min-width:801px){.pan:not(.zoom) svg{max-width:100%;height:auto}}
@media(max-width:800px){.pan.zoom svg{max-width:100%;height:auto}}
@media print{aside,select,button{display:none}body{display:block}figure{break-inside:avoid}.pan svg{max-width:100%!important;height:auto!important}}
</style>
<aside><strong>ReRAG　/　图解课</strong><nav>${nav}</nav></aside>
<main><select aria-label="选择专题"></select><a href="README.md">学习目录</a>　<a href="STAR.md">面试情景</a>　
<button id="prev">上一课</button> <button id="next">下一课</button>
<p><small>先沿箭头找输入和输出，再看菱形判断。宽图可左右滑动。正文为同目录的 Markdown 文件。</small></p>
${pages}
</main>
<script>
const all = s => Array.from(document.querySelectorAll(s))
const links = all('nav a'), picker = document.querySelector('select')
all('figure').forEach(f => {
  const b = document.createElement('button')
  b.textContent = '原图 / 适宽'
  b.onclick = () => f.querySelector('.pan').classList.toggle('zoom')
  f.querySelector('h2').prepend(b)
})
links.forEach(a => picker.add(new Option(a.textContent,a.hash)))
picker.onchange = () => location.hash = picker.value
function show(){
  const n = Math.max(0, links.findIndex(a => a.hash === location.hash))
  all('article').forEach((p,i) => p.hidden = n !== i)
  links.forEach((a,i) => i===n ? a.setAttribute('aria-current','page') : a.removeAttribute('aria-current'))
  picker.selectedIndex = n
  for(const [id,d] of [['prev',-1],['next',1]]){
    const b = document.getElementById(id)
    b.disabled = !links[n+d]
    b.onclick = () => location.hash = links[n+d].hash
  }
  window.scrollTo(0,0)
}
window.onhashchange = show
show()
</script></html>`;
}

async function build(page) {
  await page.addScriptTag({ path: mermaidBundle });
  await page.evaluate(() => mermaid.initialize({
    startOnLoad: false, securityLevel: 'strict', deterministicIds: true, deterministicIDSeed: 'stage18',
    flowchart: { htmlLabels: false, useMaxWidth: false, rankSpacing: 34, nodeSpacing: 26 },
    theme: 'base', themeVariables: { primaryColor: '#e7f6f1', primaryBorderColor: '#268173',
      primaryTextColor: '#102f42', lineColor: '#376079', fontFamily: 'Microsoft YaHei, sans-serif' }
  }));
  const links = [], articles = [];
  for (const {id, title, graphs} of chapters()) {
    links.push(`<a href="#c${id}">${title}</a>`);
    articles.push(`<article hidden><h1>${title}</h1><a href="${id}.md">打开本课正文与实验</a>`);
    for (const [i, graph] of graphs.entries()) {
      const svg = await page.evaluate(async ({key, graph}) => {
        const { svg } = await mermaid.render(key, graph);
        if (!svg.includes('<svg') || svg.includes('syntax-error')) throw Error(key);
        return svg;
      }, {key:'fig'+id+i, graph});
      const label = i === 0 ? '01　架构与数据关系' : '02　处理流程与判断';
      articles.push(`<figure><h2>${label}</h2><div class="pan" tabindex="0">${svg.trim()}</div></figure>`);
    }
    articles.push('</article>');
  }
  return layout(links.join('\n'), articles.join('\n')).replace(/[ \t]+$/gm,'') + '\n';
}

async function check(page) {
  page.on('pageerror', error => { throw error; });
  await page.goto(pathToFileURL(output).href);
  for (const width of [1440, 390]) {
    await page.setViewportSize({width, height: 860});
    for (let n = 0; n < 18; n++) {
      await page.evaluate(n => { location.hash = document.links[n].hash; show(); }, n);
      const ok = await page.evaluate(n => {
        const svgs = [...document.querySelectorAll('article:not([hidden]) svg')];
        return document.querySelector('select').selectedIndex === n && svgs.length === 2
          && document.body.scrollWidth <= innerWidth && svgs.every(s => s.clientWidth > 0 && s.querySelector('.node'));
      }, n);
      if (!ok) throw Error('Reader layout ' + width + ' chapter ' + (n + 1));
    }
    await page.click('#prev');
    await page.waitForSelector('article:nth-of-type(17):not([hidden])');
    await page.locator('article:visible figure button').first().click();
    await page.waitForSelector('article:visible .pan.zoom');
    await page.locator('article:visible figure button').first().click();
    await page.click('#next');
    await page.waitForSelector('article:nth-of-type(18):not([hidden])');
  }
  console.log('18 chapters, 36 SVGs, desktop & mobile layouts passed');
}

(async () => {
  if (!chrome || !mermaidBundle) throw Error('Usage: node scripts/render18.cjs <chrome> <mermaid.min.js>');
  const browser = await chromium.launch({executablePath: chrome, headless: true});
  try {
    const page = await browser.newPage();
    fs.writeFileSync(output, await build(page));
    await check(page);
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
