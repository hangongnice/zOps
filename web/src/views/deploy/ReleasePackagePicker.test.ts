import { mount } from '@vue/test-utils'
import { expect, it } from 'vitest'
import ReleasePackagePicker from './ReleasePackagePicker.vue'

it('多文件拖放不静默选择第一项，重选单个文件后清除提示', async () => {
  const view = mount(ReleasePackagePicker, { props: {
    accept:'.zip', shortLabel:'ZIP', rule:'测试规则', picked:null, busy:false,
  } })
  const file = new File(['demo'], 'fixture.zip')
  const zone = view.get('.rel-dropzone')
  await zone.trigger('drop', { dataTransfer:{ files:[file, file] } })
  expect(view.emitted('select')).toBeUndefined()
  expect(view.get('[role=alert]').text()).toContain('一次只能选择一个')
  await zone.trigger('drop', { dataTransfer:{ files:[file] } })
  expect(view.emitted('select')).toEqual([[file]])
  expect(view.find('[role=alert]').exists()).toBe(false)
  view.unmount()
})

it('仅传出实际选择的文件，上传过程中拒绝替换，移除时通知父页面', async () => {
  const view = mount(ReleasePackagePicker, { props: {
    accept:'.zip', shortLabel:'ZIP', rule:'测试规则', picked:null, busy:false,
  } })
  const file = new File(['demo'], 'fixture.zip')
  await view.get('.rel-dropzone').trigger('drop', { dataTransfer:{ files:[file] } })
  expect(view.emitted('select')).toEqual([[file]])
  await view.setProps({busy:true})
  await view.get('.rel-dropzone').trigger('drop', { dataTransfer:{ files:[file] } })
  await view.get('input').trigger('change')
  expect(view.emitted('select')).toHaveLength(1)
  await view.setProps({picked:file, busy:false})
  expect(view.text()).toContain('fixture.zip')
  await view.get('.link-btn.danger').trigger('click')
  expect(view.emitted('select')).toEqual([[file],[null]])
  view.unmount()
})
