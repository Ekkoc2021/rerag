import test from 'node:test'
import assert from 'node:assert/strict'
import { answerHeaders, preview, publicationLabel, versions } from '../src/agents.ts'
test('公开的版本选择不能与手工策略混用', () => {
  const manual = { strategy: 'ADVANCED', backend: 'MILVUS', expansion: 'HYDE' }
  assert.deepEqual(answerHeaders('help@3', manual), { 'X-Rerag-Agent': 'help@3' })
  assert.equal(answerHeaders('', manual)['X-Rerag-Backend'], 'MILVUS')
})
test('按版本数字排序，明确区分发布、切换、回退和下线', () => {
  assert.deepEqual(
    versions({ 'x@1': {}, 'x@11': {}, 'x@3': {} }).map((v) => v.ref),
    ['x@11', 'x@3', 'x@1'],
  )
  const active = { x: 'x@3' }
  assert.deepEqual(
    ['x@1', 'x@3', 'x@11', 'y@1'].map((v) => publicationLabel(v, active)),
    ['回退', '下线', '切换', '发布'],
  )
})
test('预览以纯文本替换全部占位符', () => {
  assert.equal(preview('{{agent}} {{audience}} {{agent}}', { name: '$&', audience: '读者' }), '$& 读者 $&')
})
