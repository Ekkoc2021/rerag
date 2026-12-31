import test from 'node:test'
import assert from 'node:assert/strict'
import { newLab, log, position, poll, handle, commit, restart, advance } from '../kafka.ts'

test('a crash after the side effect resumes at committed without a second write', () => {
  const lab = newLab()
  poll(lab)
  commit(lab)
  assert.equal(position(lab, 0), 1)
  assert.equal(lab.saved[0][0], 0)
  handle(lab)
  restart(lab)
  assert.equal(position(lab, 0), 0)
  poll(lab)
  assert.equal(lab.pending.id, 'A')
  handle(lab)
  commit(lab)
  assert.equal(lab.writes, 1)
  assert.equal(lab.reads, 2)
  poll(lab)
  assert.equal(lab.pending.id, 'C')
  restart(lab)
  assert.equal(position(lab, 0), 1)
})

test('an independent read-only group does not share offsets or apply business changes', () => {
  const lab = newLab()
  lab.group = 1
  for (const [partition, records] of log.entries()) {
    lab.partition = partition
    for (const id of records) {
      poll(lab)
      assert.equal(lab.pending.id, id)
      handle(lab)
      commit(lab)
    }
    poll(lab)
    assert.equal(lab.pending, null)
  }
  assert.equal(lab.writes, 0)
  assert.deepEqual(lab.saved, [
    [0, 0, 0],
    [2, 1, 1],
  ])
  lab.group = 0
  assert.equal(position(lab, 0), 0)
})

test('lag may be zero while the DB owns the retry, advancing does not move offsets', () => {
  const lab = newLab()
  lab.partition = 1
  poll(lab)
  handle(lab, true)
  commit(lab)
  assert.equal(log[1].length - lab.saved[0][1], 0)
  assert.equal(lab.tasks.B, 'RETRY')
  advance(lab)
  advance(lab)
  assert.equal(lab.tasks.B, 'DONE')
  assert.equal(lab.writes, 1)
  assert.deepEqual(lab.saved[0], [0, 1, 0])
})
