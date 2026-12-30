import test from 'node:test'
import assert from 'node:assert/strict'
import { endpoint, lines, mayReview, statusLabel, reachable, percent, thresholdGap, byRisk, when } from '../src/lib/rules.ts'
import { preserveIds } from '../src/lib/entityId.ts'
import { executionResult } from '../src/lib/auditResult.ts'
test('list timestamps use the local clock and keep empty and invalid values distinct from epoch zero', () => {
  for (const value of [null, undefined, '', 'not-a-date']) assert.equal(when(value), '—')
  for (const value of ['1970-01-01T00:00:00Z', '2026-12-26T11:25:00+08:00']) {
    assert.equal(when(value), new Date(value).toLocaleString('zh-CN', {
      month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
    }))
  }
})
test('阈值差按页面精度显示', () => {
  const a = { metric: 'disk', value: 92.4, threshold: 85 }
  assert.equal(thresholdGap(a), '高于阈值 7.4 个百分点')
  assert.equal(thresholdGap({ ...a, metric: 'cpu', value: 80.04 }), '低于阈值 5 个百分点')
  for (const edit of [{ threshold: null }, { value: null }, { value: NaN }, { metric: 'load1' },
    { metric: 'ssh_failures' }, { value: 85.01 }]) assert.equal(thresholdGap({ ...a, ...edit }), '')
})
test('workspace origin and prefix', () => {
  assert.equal(
    endpoint('https://ops.example.org:8090/', '/team-edition/'),
    'https://ops.example.org:8090/team-edition'
  )
  for (const url of ['https://foo@host', 'https://host?a', 'https://a/api', 'file://host', 'https://foo#bar'])
    assert.throws(() => endpoint(url, ''))
  for (const prefix of ['//a', '/../', '/a?b', '/a#b'])
    assert.throws(() => endpoint('https://example.org', prefix))
})
test('undefined, stale and zero are different', () => {
  assert.equal(percent(null), '—')
  assert.equal(percent(0), '0%')
  assert.equal(statusLabel({ status: 'online', stale: true }), '在线 · 过期')
  assert.equal(reachable({ status: 'online', stale: true }), false)
  const segments = lines(
    [
      { time: 100, value: 0 },
      { time: 120, value: 1 },
      { time: 130, value: null },
      { time: 140, value: 50 },
      { time: 900, value: 12 }
    ],
    0,
    1000
  )
  assert.equal(segments.length, 3)
  assert.ok(segments[0].startsWith('30.00,98.00'))
})
test('approval scope, role, pending state, expiry and self review', () => {
  const p = { teamId: 3, applicantId: 12, status: 'PENDING' }
  assert.ok(mayReview(p, 7, 3, 'ADMIN'))
  for (const tuple of [
    [p, '12', 3, 'ADMIN'],
    [p, 7, 4, 'ADMIN'],
    [p, 7, 3, 'OPERATOR'],
    [{ ...p, status: 'UNKNOWN' }, 7, 3, 'ADMIN'],
    [{ ...p, expiresAt: '2020-10-01' }, 7, 3, 'ADMIN']
  ])
    assert.equal(mayReview(...tuple), false)
  assert.match(executionResult({ allowed: true, exitCode: -1 }), /核对/)
  assert.match(executionResult({ allowed: true, exitCode: null }), /未记录/)
})
test('large IDs survive parsing, priority precedes recency', () => {
  assert.equal(JSON.parse(preserveIds('{"id":9223372036854775806}')).id, '9223372036854775806')
  assert.ok(byRisk({ level: 'critical' }, { level: 'warning' }) < 0)
})
