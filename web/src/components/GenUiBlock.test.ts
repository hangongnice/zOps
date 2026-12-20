import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import GenUiBlock from './GenUiBlock.vue'

/** 交互卡的点击行为：点一下就要把「用户的意思」准确回传给模型。 */
describe('GenUiBlock', () => {
  it('choice：点选项立即回传该选项，并把卡片锁住', async () => {
    const w = mount(GenUiBlock, {
      props: {
        spec: {
          type: 'choice',
          title: '怎么继续？',
          options: [{ label: '直接装' }, { label: '先看计划', value: '先看施工计划' }],
        },
      },
    })
    await w.findAll('.g-opt')[1].trigger('click')

    expect(w.emitted('submit')).toEqual([['先看施工计划']])
    expect(w.text()).toContain('已发送：先看计划')
    expect(w.findAll('.g-opt')[0].attributes('disabled')).toBeDefined()
  })

  it('multi：勾选多项后提交，拼成一句好读的话', async () => {
    const w = mount(GenUiBlock, {
      props: {
        spec: { type: 'multi', options: [{ label: '备份配置' }, { label: '重启服务' }] },
      },
    })
    await w.findAll('.g-opt')[0].trigger('click')
    await w.findAll('.g-opt')[1].trigger('click')
    await w.find('.g-submit').trigger('click')

    expect(w.emitted('submit')).toEqual([['我选择：备份配置、重启服务']])
  })

  it('form：必填没填时拦住，填完再提交', async () => {
    const w = mount(GenUiBlock, {
      props: {
        spec: {
          type: 'form',
          fields: [{ label: '版本', required: true }, { label: '端口' }],
        },
      },
    })
    await w.find('.g-submit').trigger('click')
    expect(w.emitted('submit')).toBeUndefined()
    expect(w.text()).toContain('请填写「版本」')

    const inputs = w.findAll('.g-input')
    await inputs[0].setValue('8.4')
    await inputs[1].setValue('3306')
    await w.find('.g-submit').trigger('click')

    expect(w.emitted('submit')).toEqual([['提交信息：\n版本：8.4\n端口：3306']])
  })

  it('只读场景（专家发言）点不动', async () => {
    const w = mount(GenUiBlock, {
      props: {
        interactive: false,
        spec: { type: 'choice', options: [{ label: '选项' }] },
      },
    })
    await w.find('.g-opt').trigger('click')
    expect(w.emitted('submit')).toBeUndefined()
  })
})

it('父级拒绝后允许再次提交', async () => {
  let tries = 0
  const w = mount(GenUiBlock, {
    props: { spec: { type: 'choice', title: '确认', options: [{ label: '继续' }] } },
    global: { provide: { 'diagnose-choice': async (_: string, done: () => void) => { if (++tries === 2) done() } } },
  })
  await w.find('.g-opt').trigger('click')
  expect(w.text()).not.toContain('已发送')
  await w.find('.g-opt').trigger('click')
  expect(w.text()).toContain('已发送')
})
