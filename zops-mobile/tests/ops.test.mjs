import test from 'node:test'
import assert from 'node:assert/strict'
import {
  childPath,
  sameTask,
  taskBody,
  validProcess,
  verifyProcess,
  groupBody,
  sameGroup
} from '../src/lib/ops.ts'
import { matchingTools } from '../src/lib/catalog.ts'
test('process identity must remain unchanged even if the PID was recycled', () => {
  const p = {
    pid: 43,
    bootId: '12345678-1234-1234-1234-123456781234',
    startTicks: '78888',
    user: 'ops',
    command: 'test-app'
  }
  assert(validProcess(p))
  for (const change of [{ pid: 1 }, { bootId: null }, { startTicks: 'bad' }])
    assert(!validProcess({ ...p, ...change }))
  for (const change of [
    { startTicks: '78889' },
    { bootId: '00000000-1234-1234-1234-123456781234' },
    { command: 'other' }
  ])
    assert.throws(() => verifyProcess(p, { ...p, ...change }))
  assert.doesNotThrow(() => verifyProcess(p, { ...p, cpuPct: 1 }))
})
test('group editing preserves 64-bit member IDs and detects concurrent changes', () => {
  const g = { name: 'group', description: '', type: 'GROUP', id: 1, hostIds: ['9223372036854775805', 4] }
  assert.deepEqual(groupBody(g).hostIds, ['9223372036854775805', '4'])
  assert(!sameGroup(g, { ...g, hostIds: [4] }))
  assert.throws(() => groupBody({ ...g, hostIds: [] }))
  assert.throws(() => groupBody({ ...g, hostIds: ['1e3'] }))
})
test('schedule edits reject empty targets and changed task content', () => {
  const t = {
    id: 1,
    createdBy: 'x',
    hostId: 2,
    name: ' nightly ',
    cronExpr: '0 0 * * *',
    enabled: 0,
    groupName: '',
    command: 'uptime'
  }
  const b = taskBody(t)
  assert.equal(b.enabled, 0)
  assert.equal(b.name, 'nightly')
  assert(!('createdBy' in b))
  assert(!sameTask(t, { ...t, hostId: 9 }))
  assert(!sameTask(t, { ...t, command: 'other' }))
  for (const bad of [{ command: '' }, { hostId: 0 }, { cronExpr: 'bad' }])
    assert.throws(() => taskBody({ ...t, ...bad }))
})
test('directory tools only accept single clean filenames', () => {
  assert.equal(childPath('/tmp', '文件 1.log'), '/tmp/文件 1.log')
  assert.equal(childPath('/', 'one'), '/one')
  for (const name of ['..', 'a/b', '/etc', 'x\\y', 'a\n', ' x', 'a\0b'])
    assert.throws(() => childPath('/data', name))
})
test('search ignores case and spaces', () => {
  assert.equal(matchingTools(' cpu ')[0].items[0].label, '进程管理')
})
