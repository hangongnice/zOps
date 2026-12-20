import { expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import NotificationInbox from './NotificationInbox.vue'

it('任何重排、插入、移除其他行后，选中项仍对应原来的业务类型和记录', async () => {
  const items = (keys: string[]) => keys.map((key, index) => ({
    id: -(index + 1), refType: key.split('/')[0], refId: Number(key.split('/')[1]),
    taskLabel: '待处理', type: 'TEAM', title: key, content: key, read: true, createdAt: '2026-12-10T00:00:00Z',
  }))
  const keys = ['QUOTA/1', 'COMMAND/1', 'COMMAND/2']
  for (const key of keys) {
    const wrapper = mount(NotificationInbox, { props: { remote: true, items: items(keys), unread: 0, loading: false } })
    try {
      await wrapper.findAll('.notice-open')[keys.indexOf(key)].trigger('click')
      for (const a of keys) for (const b of keys) {
        if (a === b) continue
        const ordered = [a, b, ...keys.filter(k => k !== a && k !== b)]
        for (const next of [ordered, ['POST/1', ...ordered], ordered.filter(k => k === key || k === b)]) {
          await wrapper.setProps({ items: items(next) })
          expect(wrapper.get('.notice-detail h2').text(), JSON.stringify({ key, next })).toBe(key)
          expect(wrapper.get('[aria-current=true] strong').text()).toBe(key)
        }
      }
    } finally { wrapper.unmount() }
  }
})
