import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { library } from '../../../scripts/academy/library.mjs'
import { root } from '../../../scripts/academy/runtime.mjs'
import { parse } from '../reader.ts'

const { field, kafkaRuns } = library()
const chapter = (id) => parse(field.find((lesson) => lesson.id === id).body)

test('model chapters form an uninterrupted reading route with optional lab records', () => {
  const chapters = field.filter((lesson) => lesson.id.length === 2)
  assert.deepEqual(
    chapters.map((lesson) => lesson.id),
    ['71', '72', '73', '74', '75', '76', '77', '78'],
  )
  const optional = field.filter((lesson) => lesson.id.startsWith('72-'))
  assert.equal(optional.length, 15)
  assert.deepEqual(
    optional.map((lesson) => lesson.id.slice(3)),
    kafkaRuns.map((run) => run.id),
  )
  assert.equal(chapter('72').filter((block) => block.kind === 'h3').length, 15)
  assert.equal(chapter('78').filter((block) => block.kind === 'h3').length, 18)
})

test('the reader retains both Kafka topics, the group position and the task outcome', () => {
  const diagram = chapter('73').find(
    (block) =>
      block.kind === 'code' &&
      block.value.includes('__consumer_offsets') &&
      block.value.includes('ingestion_job'),
  )
  for (const label of [
    'rerag.ingestion.v1',
    'rerag-blue-ingestion-v1',
    '→ 42',
    'ingestion_job',
    'DONE',
  ]) {
    assert.ok(diagram?.value.includes(label), label)
  }
  for (const { id, body } of field) {
    assert.ok(body.split('\n')[2]?.trim(), id)
    for (const block of parse(body)) {
      if (block.kind !== 'table') continue
      for (const row of block.rows) assert.equal(row.length, block.rows[0].length, id)
    }
  }
})

test('field guide links resolve to repository files without requiring a broker', () => {
  const folder = join(root, 'docs/field78')
  for (const file of readdirSync(folder).filter((name) => name.endsWith('.md'))) {
    const body = readFileSync(join(folder, file), 'utf8')
    for (const [, href] of body.matchAll(/\]\(([^)#]+)(?:#[^)]*)?\)/g)) {
      if (!/^https?:/.test(href)) assert.ok(existsSync(join(folder, href)), file + ' → ' + href)
    }
  }
})
