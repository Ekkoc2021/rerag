// Same host, same identity, alternating order. Each trial opens a new, unpinned conversation-free request.
import assert from 'node:assert/strict'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { live } from './stream-client.mjs'

assert.equal(process.env.RERAG_STREAM_ON_HOST, '1')
const cases = [
  ['retrieval', '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？', /排序|重排|rerank/i],
  ['weights', '整体设计中，长短查询的稀疏与稠密权重怎么调整？', /权重|稀疏|稠密/],
  ['hyde', '按基础篇，HyDE 用什么内容做向量检索？', /假设|假想|虚拟|生成.*回答/],
]
const endpoints = { old: 19089, new: 19092 }
for (let i = 0; i < 12; i++) {
  const [topic, question, pattern] = cases[i % cases.length]
  for (const version of i % 2 ? ['new', 'old'] : ['old', 'new']) {
    const started = performance.now()
    const row = { i, version, topic, utc: new Date().toISOString(), pieces: 0, stages: [] }
    try {
      const res = await live('MAX', { question, dimensions: {} }, 'learner', endpoints[version])
      row.status = res.status
      if (!res.ok) {
        await res.body?.cancel()
        continue
      }
      const { answer, stats } = await readLive(res, (name, data) => {
        if (name === 'stage') row.stages.push(data.stage)
        if (name === 'delta') {
          row.firstText ??= Math.round(performance.now() - started)
          row.pieces++
        }
      })
      Object.assign(row, {
        stats,
        outcome: answer.outcome,
        reason: answer.refusalReason,
        citations: answer.citations.length,
        cached: answer.cached,
        term: pattern.test(answer.answer ?? ''),
      })
    } catch {
      row.error = 'transport_or_protocol'
    } finally {
      row.ms = Math.round(performance.now() - started)
      console.log(JSON.stringify(row))
    }
  }
}
