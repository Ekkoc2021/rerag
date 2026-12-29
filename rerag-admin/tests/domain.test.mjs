import test from 'node:test'
import assert from 'node:assert/strict'
import { accessKey, canWithdraw, visiblePages, dimensions, csvCell } from '../src/domain.ts'

function member(permissions = ['READ'], spaces = ['course'], publicationSpaces = []) {
  return {
    actor: 'tester',
    tenant: 'primary',
    revision: 1,
    administrator: false,
    access: {
      active: true,
      roles: [],
      permissions,
      spaces,
      publicationSpaces,
      historyAfter: '1970-01-01T00:00:00Z',
    },
  }
}
test('reader sees no privileged operations', () => {
  assert.deepEqual(visiblePages(member()), [
    'overview',
    'documents',
    'graph',
    'studio',
    'history',
    'profile',
  ])
})
test('empty grants do not expose knowledge or business controls', () => {
  assert.deepEqual(visiblePages(member(['READ'], [])), ['overview', 'profile'])
})
test('meeting desk requires a business read grant', () => {
  assert.ok(visiblePages(member(['READ'], ['retail'])).includes('meeting'))
  assert.ok(!visiblePages(member(['PUBLISH'], ['staff'])).includes('meeting'))
})
test('inactive member has no navigation', () => {
  const user = member()
  user.access.active = false
  assert.deepEqual(visiblePages(user), [])
})
test('a publisher without OPERATE can use the queue independently', () => {
  assert.deepEqual(visiblePages(member(['PUBLISH'], ['course'], ['course'])), [
    'overview',
    'jobs',
    'profile',
  ])
})
test('audit and administrator rights are independent', () => {
  const auditor = member(['AUDIT'], [])
  assert.deepEqual(visiblePages(auditor), ['overview', 'audit', 'profile'])
  const admin = { ...member(), administrator: true }
  assert.ok(
    ['users', 'departments', 'roles', 'audit', 'feedback', 'governance', 'quality'].every((k) =>
      visiblePages(admin).includes(k),
    ),
  )
  assert.equal(visiblePages(admin).includes('operations'), false)
})
test('sandbox review requires both permission and scope', () => {
  assert.equal(visiblePages(member(['REVIEW'])).includes('reviews'), false)
  const reviewer = member(['REVIEW'], ['sandbox', 'course'])
  assert.ok(visiblePages(reviewer).includes('reviews'))
  assert.equal(canWithdraw(reviewer, 'sandbox-test', 'course'), false)
  assert.equal(canWithdraw(reviewer, 'other', 'sandbox'), false)
  assert.equal(canWithdraw(reviewer, 'sandbox-test', 'sandbox'), true)
})
test('publish scope never includes a separate read-only space', () => {
  const user = member(['READ', 'PUBLISH'], ['sandbox', 'course'], ['sandbox'])
  assert.equal(canWithdraw(user, 'guide', 'course'), false)
  assert.equal(canWithdraw(user, 'guide', 'sandbox'), true)
})
test('authorization fingerprint ignores set order and unrelated directory writes', () => {
  const user = member(['READ', 'OPERATE'], ['course', 'sandbox'])
  assert.equal(
    accessKey(user),
    accessKey({ ...member(['OPERATE', 'READ'], ['sandbox', 'course']), revision: 8 }),
  )
  const previous = accessKey(user)
  user.access.historyAfter = '2026-05-01T00:00:00Z'
  assert.notEqual(accessKey(user), previous)
})
test('dimension map is text only', () => {
  assert.deepEqual(dimensions(' '), {})
  assert.deepEqual(dimensions('{"region":"north"}'), { region: 'north' })
  for (const bad of ['{', 'null', '[]', '{"region":true}', '{"region":["a"]}', '{"":"a"}'])
    assert.throws(() => dimensions(bad))
})
test('spreadsheet export treats formulas and double quotes as text', () => {
  assert.equal(csvCell('A"B'), '"A""B"')
  for (const value of ['=2+2', ' +sum()', '-1', '\t@A']) assert.equal(csvCell(value)[1], "'")
})
