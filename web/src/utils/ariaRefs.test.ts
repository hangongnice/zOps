import { expect, it } from 'vitest'
import { pruneBrokenAriaRefs } from './ariaRefs'

it('保留混合 ARIA 引用中仍然有效的说明', () => {
  document.body.innerHTML = '<span id="valid">有效说明</span><button aria-describedby="valid missing">操作</button>'
  pruneBrokenAriaRefs()
  expect(document.querySelector('button')?.getAttribute('aria-describedby')).toBe('valid')
  document.body.innerHTML = ''
})
