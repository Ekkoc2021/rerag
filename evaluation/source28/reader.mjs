// Build the offline reader using the local development tools. No remote assets.
import assert from 'node:assert/strict'
import { readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL, fileURLToPath } from 'node:url'
import { chromium } from '../../rerag-admin/node_modules/playwright-core/index.mjs'

const here = fileURLToPath(new URL('.', import.meta.url))
const root = resolve(here, '../../docs/backend28')
const destination = resolve(root, 'reader.html')
const modules = resolve(process.env.READER_MODULES || '.m2/teach18-diagrams/node_modules')
const ids = ['home', ...Array.from({ length: 18 }, (_, i) => String(i + 1).padStart(2, '0'))]

const escapeHtml = s => s.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')

// Keep one full-width code row beneath each breakpoint. Preserve the original file link.
async function addSnippets(html, id) {
  const rows = html.matchAll(/<tr>\s*<td><a href="([^"]+\.(?:java|py))#L(\d+)">([^<]+)<\/a><\/td>\s*<td>[^]*?<\/td>\s*<\/tr>/g)
  let count = 0
  for (const [original, path, number, label] of rows) {
    const lines = (await readFile(resolve(root, decodeURIComponent(path)), 'utf8')).split(/\r?\n/)
    const first = Math.max(1, Number(number) - 4)
    const key = `source-${id}-${++count}`
    const window = lines.slice(first - 1, Number(number) + 5)
    const indent = Math.min(...window.filter(line => line.trim()).map(line => line.search(/\S/)))
    const snippet = window.map((line, i) => {
      const n = first + i
      const text = `<i>${n}</i>${escapeHtml(line.slice(indent))}`
      return n === Number(number) ? `<mark>${text}</mark>` : text
    }).join('\n')
    const button = `<button aria-expanded="false" aria-controls="${key}">查看附近源码</button>`
    const detail = `<tr id="${key}" hidden><td colspan="2"><pre aria-label="${label}"><code>${snippet}</code></pre></td></tr>`
    html = html.replace(original, () => original.replace('</a>', '</a><br>' + button) + detail)
  }
  assert.ok(count >= 4 && count === (html.match(/\.(?:java|py)#L\d+">\w+\.\w+ · /g) || []).length, id)
  return html
}

async function build(page) {
  const { marked } = await import(pathToFileURL(resolve(modules, 'marked/lib/marked.esm.js')))
  await page.addScriptTag({ path: resolve(modules, 'mermaid/dist/mermaid.min.js') })
  await page.evaluate(() => mermaid.initialize({
    startOnLoad: false, theme: 'base',
    themeVariables: {
      fontFamily: 'Microsoft YaHei, sans-serif', primaryColor: '#e5f4f0',
      primaryBorderColor: '#28887d', primaryTextColor: '#153945', lineColor: '#50747a',
      secondaryColor: '#fff3cf', tertiaryColor: '#e5edf7', edgeLabelBackground: '#ffffff',
    },
    flowchart: { htmlLabels: false, curve: 'basis', rankSpacing: 34 },
  }))
  const nav = []
  const articles = []
  for (const id of ids) {
    const file = id === 'home' ? 'README.md' : id + '.md'
    const md = await readFile(resolve(root, file), 'utf8')
    const title = md.split('\n')[0].split('　')[1]
    const chart = md.split('```mermaid\n')[1].split('```')[0]
    const svg = await page.evaluate(async ({ chart, id }) => {
      const { svg } = await mermaid.render('flow' + id, chart)
      return svg
    }, { chart, id })
    let html = marked.parse(md)
      .replace(/<pre><code class="language-mermaid">[\s\S]*?<\/code><\/pre>/,
        () => '<figure>' + svg + '</figure>')
      .replace(/href="(\d\d)\.md"/g, 'href="#$1"')
      .replaceAll('href="README.md"', 'href="#home"')
      .replaceAll('href="reader.html"', 'href="#01"')
      .replace(/<p><strong>(\d+．[^<]*？)<\/strong><\/p>\s*<p>(.*?)<\/p>/g,
        '<details><summary>$1</summary><p>$2</p></details>')
    if (id !== 'home') {
      assert.ok(html.split('<details>').length >= 4, id)
      html = await addSnippets(html, id)
      html = html.replace('<h2>面试官接着问</h2>', '<h2>面试官接着问</h2><p>先口述，再展开参考答案。</p>')
    }
    nav.push(`<a href="#${id}"><b>${id === 'home' ? '00' : id}</b>${id === 'home' ? '课程地图' : title}</a>`)
    const next = ids[ids.indexOf(id) + 1] || 'home'
    articles.push(`<article data-page="${id}" hidden>${html}
      <footer><a href="${file}">Markdown 原文</a><a href="#${next}">${next === 'home' ? '返回地图' : '下一讲　' + next} →</a></footer></article>`)
  }
  const template = await readFile(resolve(here, 'reader.template.html'), 'utf8')
  await writeFile(destination, template.replace('<!-- nav -->', () => nav.join('\n'))
    .replace('<!-- chapters -->', () => articles.join('\n')))
}

async function review(page) {
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  await page.goto(pathToFileURL(destination).href)
  assert.equal(await page.locator('figure svg').count(), 19)
  assert.equal(await page.locator('details').count(), 55)
  for (const width of [1340, 390]) {
    await page.setViewportSize({ width, height: 880 })
    for (const id of ids) {
      await page.evaluate(id => { location.hash = id }, id)
      const article = page.locator(`article[data-page="${id}"]`)
      await article.waitFor({ state: 'visible' })
      assert.ok(await article.locator('svg').first().isVisible(), id)
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), id)
      if (id !== 'home') {
        const expand = article.locator('button').first()
        await expand.click()
        assert.ok(await article.locator('mark:visible').first().isVisible())
        assert.ok(await article.locator('td pre code:visible').first().evaluate(code =>
          getComputedStyle(code).backgroundColor === 'rgba(0, 0, 0, 0)'))
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), id)
        await expand.click()
        const first = article.locator('details').first()
        await first.locator('summary').click()
        assert.ok(await first.locator('p').isVisible())
        await first.locator('summary').click()
      }
    }
  }
  await page.locator('#find').fill('Milvus')
  assert.equal(await page.locator('nav a:visible').count(), 1)
  await page.locator('nav a:visible').click()
  await page.locator('article[data-page="05"]').waitFor({ state: 'visible' })
  assert.deepEqual(errors, [])
  console.log('PASS desktop and mobile, 19 diagrams, 55 prompts, navigation, search and',
    await page.locator('mark').count(), 'source snippets')
}

const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true })
try {
  const page = await browser.newPage({ offline: true })
  if (!process.argv.includes('--check')) await build(page)
  await review(page)
} finally {
  await browser.close()
}
