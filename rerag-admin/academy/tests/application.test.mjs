import test from 'node:test'
import assert from 'node:assert/strict'
import { capacity } from '../../src/sizing.ts'
import { library } from '../../../scripts/academy/library.mjs'
import { days } from '../plan.ts'
import { parse } from '../reader.ts'

test('capacity follows groups, then local slots, never multiplies credentials', () => {
  const a = {
    groups: 1,
    keys: 1,
    slots: 10,
    seconds: 2,
    rpm: 300,
    tpm: 300000,
    tokens: 1000,
    nodes: 2,
    local: 8,
    calls: 2,
    bypass: 20,
  }
  assert.equal(capacity(a).answers, 3.125)
  assert.equal(capacity({ ...a, keys: 20 }).answers, 3.125)
  assert.equal(capacity({ ...a, groups: 2 }).answers, 5)
  assert.equal(capacity({ ...a, groups: 2, nodes: 3 }).peak, 10)
  assert.equal(capacity({ ...a, tokens: 4000 }).bottleneck, 'TPM')
  assert.equal(capacity({ ...a, bypass: 100 }), undefined)
})

test('all application chapters are readable and on the learning path', () => {
  const { books } = library()
  for (let id = 79; id <= 90; id++) {
    const chapter = books.find((b) => b.id === 'story' + id)
    assert.ok(chapter?.body.length > 540, String(id))
    assert.ok(parse(chapter.body).length > 6, String(id))
    assert.ok(
      days.some((d) => d.further.includes(String(id))),
      String(id),
    )
  }
})
