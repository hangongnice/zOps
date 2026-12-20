import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ServiceBlockedStage from './ServiceBlockedStage.vue'

describe('ServiceBlockedStage', () => {
  it('渲染虚化骨架列头与居中浮层，点击主动作与重试触发对应事件', async () => {
    const w = mount(ServiceBlockedStage, {
      props: {
        title: '未检测到 Caddy，请进入应用商店点击安装！',
        actionText: '去应用商店安装',
        manualHint: '或手动安装：apt install caddy / dnf install caddy',
        columns: ['站点名', '域名', '协议', '上游', '操作'],
        primaryGhostLabel: '新增反向代理',
      },
    })
    expect(w.text()).toContain('未检测到 Caddy，请进入应用商店点击安装！')
    expect(w.text()).toContain('apt install caddy')
    expect(w.findAll('.svc-ghost-thead span').map((s) => s.text())).toEqual(['站点名', '域名', '协议', '上游', '操作'])

    await w.get('.svc-float-link').trigger('click')
    await w.get('.svc-float-refresh').trigger('click')
    expect(w.emitted('action')).toHaveLength(1)
    expect(w.emitted('retry')).toHaveLength(1)
  })

  it('无主动作时仅展示重新检测按钮', async () => {
    const w = mount(ServiceBlockedStage, {
      props: {
        title: '未检测到配置目录',
        columns: ['站点名', '域名'],
      },
    })
    expect(w.find('.svc-float-refresh').exists()).toBe(false)
    await w.get('.svc-float-link').trigger('click')
    expect(w.emitted('retry')).toHaveLength(1)
  })

  it('支持展示详细说明、排查提示列表与扩展动作插槽', () => {
    const w = mount(ServiceBlockedStage, {
      props: {
        title: '无法获取目标主机的 Docker 服务状态',
        message: '当前 SSH 账号无访问权限。',
        tips: ['加入 docker 组后重新登录'],
        columns: ['容器名称', '状态'],
      },
      slots: {
        extra: '<button type="button" class="extra-act">AI 部署指导</button>',
      },
    })
    expect(w.text()).toContain('当前 SSH 账号无访问权限。')
    expect(w.text()).toContain('加入 docker 组后重新登录')
    expect(w.find('.extra-act').exists()).toBe(true)
  })
})
