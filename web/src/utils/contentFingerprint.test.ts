import { expect, it } from 'vitest'
import { contentFingerprint } from './contentFingerprint'
it('相同元数据不同内容得到不同续传身份', async () => {
  const a = new File(['aaaaa'], 'same.txt', { lastModified: 1 })
  const b = new File(['bbbbb'], 'same.txt', { lastModified: 1 })
  expect(await contentFingerprint(a)).not.toBe(await contentFingerprint(b))
  expect(await contentFingerprint(a)).toMatch(/^[a-f0-9]{64}$/)
})
it('取消摘要计算时终止，不进入上传', async () => {
  const cancel = new AbortController(); cancel.abort()
  await expect(contentFingerprint(new File(['abc'], 'x'), cancel.signal)).rejects.toThrow('已取消上传')
})
