import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ContainerPorts from './ContainerPorts.vue'

const render = (ports:string) => mount(ContainerPorts,{props:{name:'gateway',ports}})
describe('容器端口', () => {
  it('优先已发布映射，仅归并同协议同端口的双栈通配地址，展开保留每条原文', () => {
    const rows = ['80/tcp','0.0.0.0:8080->80/tcp','[::]:8080->80/tcp',':::8080->80/udp','127.0.0.1:8080->80/tcp']
    const view = render(rows.join(', '))
    expect(view.get('summary').text()).toContain('8080 → 80/TCP')
    expect(view.get('summary').text()).toContain('全部 IPv4 / IPv6 地址')
    expect(view.get('summary b').text()).toBe('+3')
    expect(view.findAll('li').map(li => li.text())).toEqual(rows)
  })
  it.each([
    ['127.0.0.2:8080->80/tcp', '本机 127.0.0.2'],
    ['[::1]:8123->53/udp', '本机 [::1]'],
    ['[2001:db8::1]:8080->80/tcp','[2001:db8::1]'],
    [':::443->443/tcp','全部 IPv6 地址'],
    ['192.0.2.4:8080-8082->80-82/udp','8080-8082 → 80-82/UDP'],
    ['53/udp','未发布'],['not-a-port','原始值'],['0.0.0.0:99999->80/tcp','原始值'],
  ])('显示 %s 的绑定语义', (raw, expected) => {
    expect(render(raw).get('summary').text()).toContain(expected)
  })
  it('端口范围独占首行，双栈地址和剩余映射数量放在说明区', () => {
    const view = render('0.0.0.0:21115-21119->21115-21119/tcp, [::]:21115-21119->21115-21119/tcp, 21116/udp')
    expect(view.get('summary > code').text()).toBe('21115-21119 → 21115-21119/TCP')
    expect(view.get('.port-disclosure .port-scope').text()).toBe('全部 IPv4 / IPv6 地址')
    expect(view.get('.port-disclosure b').text()).toBe('+1')
    expect(view.get('summary').attributes('aria-label')).toContain('另有 1 条映射')
    expect(view.findAll('li')).toHaveLength(3)
  })
  it('空端口不提供无内容的展开按钮', () => {
    const w = render(' , ')
    expect(w.find('summary').exists()).toBe(false)
    expect(w.text()).toBe('—')
  })
})
