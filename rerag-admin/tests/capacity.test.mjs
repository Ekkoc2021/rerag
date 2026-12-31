import test from 'node:test'
import assert from 'node:assert/strict'
import { channelSummary, fleetSummary, roleLabel, scenarios } from '../src/capacity.ts'

test('普通与流式传输独立汇总，限流、其他拒绝与故障不重叠', () => {
  const lane = channelSummary({ active: 3, served: 50, limited: 3, rejected: 1, error: 6, meanMs: 121 })
  assert.equal(lane.total, 60)
  assert.equal(lane.parts.find((item) => item.kind === 'limited').percent, 5)
  assert.equal(lane.parts.find((item) => item.kind === 'error').percent, 10)
  assert.equal(lane.active, 3)
})

test('新实例零样本不会产生无效比率，不编造均值与当前在途', () => {
  const lane = channelSummary({ active: null, served: 0, limited: 0, rejected: 0, error: 0, meanMs: null })
  assert.ok(lane.parts.every((item) => item.percent === 0))
  assert.equal(lane.meanMs, null)
  assert.equal(lane.active, null)
})

test('心跳不可读、未登记、已过期与正常分别呈现，支持三种部署角色和排障场景', () => {
  assert.equal(fleetSummary(null).state, 'missing')
  assert.equal(fleetSummary({ total: 0, fresh: 0 }).state, 'missing')
  assert.equal(fleetSummary({ total: 50, fresh: 49, nodes: [] }).label, '1 个节点心跳过期')
  assert.equal(fleetSummary({ total: 2, fresh: 2 }).state, 'fresh')
  assert.deepEqual(['combined', 'api', 'worker'].map(roleLabel), ['综合服务', '问答服务', '后台任务'])
  assert.deepEqual(
    scenarios.map((item) => item.name),
    ['客服与营业厅', '宽带装维', '网络运维'],
  )
})
