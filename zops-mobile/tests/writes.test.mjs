import test from 'node:test'
import assert from 'node:assert/strict'
import { locked, hostBody, draft, planBody, controls, checkHost } from '../src/lib/changes.ts'
const original = {
  name: 'app',
  host: 'srv.example.org',
  username: 'dev',
  id: 3,
  port: 22,
  authType: 'PASSWORD',
  teamId: 5,
  canManage: true,
  hostKeyFp: 'unused',
  updatedAt: '2026-09-01',
  specMemMb: 4096
}
test('host DTO protects secrets and immutable fields', () => {
  const form = { ...draft(original), teamId: null, id: 999, canManage: true, hostKeyFp: 'old' }
  const body = hostBody(form, original)
  assert.equal(body.teamId, 5)
  assert.equal(body.specMemMb, 4096)
  for (const k of ['password', 'hostKeyFp', 'privateKey', 'id', 'canManage']) assert(!(k in body))
  assert.throws(() => hostBody({ ...form, port: 99999 }, original))
  assert.throws(() => hostBody({ ...form, host: 'different.example.org' }, original))
  assert.throws(() => checkHost(original, { ...original, updatedAt: '2026-11-01' }))
  assert.throws(() => hostBody(form, { ...original, canManage: false }))
  assert.throws(() => hostBody({ ...form, authType: 'PRIVATE_KEY' }, original))
  assert(
    !(
      'privateKey' in hostBody({ ...form, authType: 'PRIVATE_KEY' }, { ...original, authType: 'PRIVATE_KEY' })
    )
  )
})
test('existing or denied lock never writes or unlocks', async () => {
  let writes = 0,
    unlocks = 0
  for (const held of [null, { username: 'same-account' }]) {
    const c = {
      get: async () => held,
      post: async () => ({ success: false }),
      remove: async () => {
        unlocks++
      }
    }
    await assert.rejects(locked(c, true, 'HOST', 3, 'update', async () => writes++, assert.fail))
  }
  assert.equal(writes + unlocks, 0)
})
test('lock is released after failure with original error kept', async () => {
  const calls = []
  const c = {
    get: async () => null,
    post: async () => ({ success: true }),
    remove: async (_, r) => calls.push(r)
  }
  await assert.rejects(
    locked(
      c,
      true,
      'INSPECTION',
      20,
      'save',
      async () => {
        throw Error('test')
      },
      assert.fail
    ),
    /test/
  )
  assert.deepEqual(calls, [{ resourceId: 20, resourceType: 'INSPECTION' }])
  assert.equal(await locked({}, false, 'HOST', 1, 'a', async () => 4, assert.fail), 4)
})
test('plan and container actions respect actual server contract', () => {
  const v = { name: 'p', focus: 'test', hostIds: '3,5', cronExpr: '0 8 * * *', enabled: 0, mailNotify: 0 }
  assert.deepEqual(planBody({ ...v, id: 2, createdBy: 'fake' }), v)
  assert.throws(() => planBody({ ...v, hostIds: '3,' }))
  assert.throws(() => planBody({ ...v, cronExpr: 'now' }))
  assert.deepEqual(controls('paused'), ['unpause'])
  assert.deepEqual(controls('unknown'), [])
  assert(!controls('running').includes('start'))
})
