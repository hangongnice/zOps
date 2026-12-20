import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import ConclusionCard from './ConclusionCard.vue'

const baseReport = {
  severity: 'high' as const,
  rootCause: 'nginx 配置语法错误',
  evidence: '',
  fixCommand: 'nginx -t',
  verify: 'curl -I localhost',
  options: [] as string[],
  recommend: '',
}

describe('ConclusionCard 证据核验', () => {
  it('默认收起证据、修复与复查，方案保持可直接选择', () => {
    const wrapper = mount(ConclusionCard, { props: { report: {
      ...baseReport, evidence: 'df -h 显示已满', options: ['继续排查', '确认修复'], recommend: '继续排查',
    } } })
    expect(wrapper.findAll('details')).toHaveLength(3)
    expect(wrapper.findAll('details').every(d => !(d.element as HTMLDetailsElement).open)).toBe(true)
    expect(wrapper.findAll('.opt')).toHaveLength(2)
    expect(wrapper.findAll('.opt-badge')).toHaveLength(1)
  })

  it('选择一次后保留选择结果，不会重复发送方案', async () => {
    const wrapper = mount(ConclusionCard, { props: { report: {
      ...baseReport, options: ['继续排查', '确认修复'], recommend: '继续排查',
    } } })
    await wrapper.find('.opt').trigger('click')
    expect(wrapper.emitted('choose')).toEqual([['继续排查']])
    expect(wrapper.findAll('.opt')).toHaveLength(0)
    expect(wrapper.find('.opt-chosen').text()).toContain('继续排查')
  })

  it('展开后的证据仍可定位到原始命令', async () => {
    const wrapper = mount(ConclusionCard, { props: {
      report: { ...baseReport, evidence: 'df -h 显示已满' }, tools: [{ callId: 'disk', command: 'df -h' }],
    } })
    await wrapper.find('.evidence-link').trigger('click')
    expect(wrapper.emitted('locate')).toEqual([['disk']])
  })

  it('统计已定位到原始记录的证据，并标出未验证', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: {
          ...baseReport,
          evidence: 'df -h 显示 /dev/sda1 已用 98%\n日志里出现了大量 502',
        },
        tools: [{ callId: 'c1', command: 'df -h' }],
      },
    })

    expect(wrapper.text()).toContain('1 / 2 条已关联命令（结论仍需核对）')
    expect(wrapper.text()).toContain('未验证')
  })

  it('「推断：」开头的行不计入核验统计', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: {
          ...baseReport,
          evidence: '推断：可能是内存泄漏',
        },
        tools: [],
      },
    })

    expect(wrapper.text()).toContain('0 / 0 条已关联命令（结论仍需核对）')
    expect(wrapper.text()).toContain('1 条明确标注为推断')
    expect(wrapper.text()).toContain('推断')
  })

  it('全部可追溯时不显示未验证标记', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: {
          ...baseReport,
          evidence: 'systemctl status nginx 显示 failed',
        },
        tools: [{ callId: 'c2', command: 'systemctl status nginx' }],
      },
    })

    expect(wrapper.text()).toContain('1 / 1 条已关联命令（结论仍需核对）')
    expect(wrapper.text()).not.toContain('未验证')
  })

  it('同一条命令执行多次时显示「无法唯一定位」，不随便链到第一条', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: { ...baseReport, evidence: 'df -h 显示 /dev/sda1 已用 98%' },
        tools: [
          { callId: 'a1', command: 'df -h', hostId: 1 },
          { callId: 'a2', command: 'df -h', hostId: 2 },
        ],
      },
    })

    expect(wrapper.text()).toContain('无法唯一定位')
    expect(wrapper.find('.evidence-link').exists()).toBe(false)
  })

  it('有主机且未执行时显示一键修复按钮，点击发出 remediate', async () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, tools: [] },
    })

    const btn = wrapper.find('.remediate')
    expect(btn.exists()).toBe(true)
    await btn.trigger('click')

    expect(wrapper.emitted('remediate')?.[0]).toEqual([
      { command: 'nginx -t', verify: 'curl -I localhost' },
    ])
  })

  it('没有绑主机时不显示一键修复', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: null, tools: [] },
    })
    expect(wrapper.find('.remediate').exists()).toBe(false)
  })

  it('已执行过修复时不再显示一键修复', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, fixExecuted: true, tools: [] },
    })
    expect(wrapper.find('.remediate').exists()).toBe(false)
  })
})

describe('ConclusionCard 修复状态措辞', () => {
  it('执行过写操作不能声称「已确认服务状态」', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, fixExecuted: true, tools: [] },
    })

    expect(wrapper.text()).not.toContain('确认服务状态')
    expect(wrapper.text()).not.toContain('已恢复')
  })

  it('修复进行中时按钮禁用并显示执行中，防止重复提交', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, tools: [], remediating: true },
    })

    const btn = wrapper.find('.remediate')
    expect(btn.attributes('disabled')).toBeDefined()
    expect(btn.text()).toContain('执行中')
  })

  it('自动执行模式下不能声称「在你确认后执行」', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, fixExecuted: true, tools: [] },
    })

    expect(wrapper.text()).not.toContain('在你确认后执行')
  })
})

describe('ConclusionCard 修复结果横幅', () => {
  it('复查命令跑通：显示成功样式，且不声称已恢复', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: baseReport,
        hostId: 7, reportId: 101,
        fixExecuted: true,
        tools: [],
        fixOutcome: { stage: 'verify_ok', text: '修复命令已执行；复查命令运行成功（退出码 0）。' },
      },
    })
    const banner = wrapper.find('.banner.outcome')
    expect(banner.exists()).toBe(true)
    expect(banner.classes()).toContain('ok')
    expect(banner.text()).toContain('复查命令运行成功')
    expect(wrapper.text()).not.toContain('已恢复')
  })

  it('复查失败：显示失败样式', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: baseReport,
        hostId: 7, reportId: 101,
        fixExecuted: true,
        tools: [],
        fixOutcome: { stage: 'verify_failed', text: '复查命令失败或退出码非 0，问题可能还没解决。' },
      },
    })
    const banner = wrapper.find('.banner.outcome')
    expect(banner.classes()).toContain('bad')
    expect(banner.text()).toContain('可能还没解决')
  })

  it('修复命令本身失败：显示失败样式，已执行任务不可重复提交', () => {
    const wrapper = mount(ConclusionCard, {
      props: {
        report: baseReport,
        hostId: 7, reportId: 101,
        tools: [],
        fixExecuted: true,
        fixOutcome: { stage: 'fix_failed', text: '修复命令退出码为 1，可能没有生效。' },
      },
    })
    expect(wrapper.find('.banner.outcome').classes()).toContain('bad')
    expect(wrapper.find('.remediate').exists()).toBe(false)
  })

  it('没有修复结果时不显示结果横幅', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: baseReport, hostId: 7, reportId: 101, tools: [] },
    })
    expect(wrapper.find('.banner.outcome').exists()).toBe(false)
  })
})

describe('ConclusionCard 严重度展示', () => {
  it('未知严重度显示「尚未判定」，不能显示成「无异常」', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: { ...baseReport, severity: 'unknown' as const }, tools: [] },
    })

    expect(wrapper.text()).toContain('尚未判定')
    expect(wrapper.text()).not.toContain('无异常')
    expect(wrapper.find('.card').classes()).not.toContain('ok')
  })

  it('明确 none 才显示「无异常」', () => {
    const wrapper = mount(ConclusionCard, {
      props: { report: { ...baseReport, severity: 'none' as const }, tools: [] },
    })

    expect(wrapper.text()).toContain('无异常')
    expect(wrapper.find('.card').classes()).toContain('ok')
  })
})
it('恢复已经明确选择的方案后不再显示可选按钮', () => {
  const view = mount(ConclusionCard, { props: { report: { ...baseReport, options: ['观察', '核对内核'], selectedOption: '核对内核' } } })
  expect(view.get('.opt-chosen').text()).toContain('核对内核')
  expect(view.findAll('.opt')).toHaveLength(0)
  view.unmount()
})

it('紧随完整正文且 hideSummary 为真时隐藏重复结论段并保留核验操作', () => {
  const view = mount(ConclusionCard, {
    props: {
      report: { ...baseReport, severity: 'none', rootCause: '无故障，两个容器均正常运行', evidence: 'docker ps 显示 Up' },
      tools: [{ callId: 'c1', command: 'docker ps' }],
      attached: true,
      hideSummary: true,
    },
  })
  expect(view.get('.report-title').text()).toBe('核验与操作')
  expect(view.find('.root-cause').exists()).toBe(false)
  expect(view.text()).not.toContain('无故障，两个容器均正常运行')
  expect(view.text()).toContain('无异常')
  expect(view.text()).toContain('1 / 1 已关联')
  view.unmount()
})
