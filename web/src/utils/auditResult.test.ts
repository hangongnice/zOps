import { describe, expect, it } from 'vitest'
import { executionResult } from './auditResult'
describe('audit execution results', () => {
  it('does not equate policy approval with successful execution', () => {
    expect(executionResult({ allowed: false, exitCode: 0 })).toBe('未执行')
    expect(executionResult({ allowed: true, exitCode: -1 })).toBe('执行结果待核对')
    expect(executionResult({ allowed: true, exitCode: null })).toBe('未记录执行结果')
    expect(executionResult({ allowed: true })).toBe('未记录执行结果')
  })
  it('distinguishes execution failures and non-command events', () => {
    expect(executionResult({ allowed: true, exitCode: 0 })).toBe('执行成功')
    expect(executionResult({ allowed: true, exitCode: 2 })).toBe('执行失败（2）')
    expect(executionResult({ allowed: true, exitCode: 0, source: 'SYSTEM' })).toBe('不适用')
  })
})
