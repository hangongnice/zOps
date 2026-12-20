import { mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import MdContent from './MdContent.vue'
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))

it('混排只增加两栏容器，保留正文、选项、流式光标及只读状态', async () => {
  const answer = '```genui\n{"type":"choice","options":["继续"]}\n```'
  const w = mount(MdContent, {props:{text:''}})
  try {
    for (const body of ['', '正文', '# 标题', '- 第一项\n- 第二项'])
      for (const card of ['', answer, '```genui\n{'])
        for (const streaming of [true,false]) {
          await w.setProps({text: [body,card].join('\n\n'), streaming, interactive:false})
          const split = Boolean(body && card)
          expect(w.find('.md-main').exists()).toBe(split)
          expect(w.find('.md-aside').exists()).toBe(split)
          expect(w.findAll('.stream-caret')).toHaveLength(body && streaming ? 1 : 0)
          expect(w.find('.md-genui-pending').exists()).toBe(Boolean(card && card !== answer))
          if (body) expect(w.text()).toContain(body.replace(/^(#|-) /,'').split('\n')[0])
          if (card === answer) {
            const button = w.get('button')
            expect(button.text()).toContain('继续')
            await button.trigger('click')
            expect(w.emitted('choose')).toBeUndefined()
          }
        }
    await w.setProps({text: '正文\n\n' + answer, interactive:true})
    await w.get('.md-aside button').trigger('click')
    expect(w.emitted('choose')).toEqual([['继续']])
  } finally { w.unmount() }
})
