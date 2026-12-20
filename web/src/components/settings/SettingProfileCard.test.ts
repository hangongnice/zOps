import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import { useAuthStore } from '@/stores/auth'
import SettingProfileCard from './SettingProfileCard.vue'
import { avatarPreview } from '@/utils/avatarPreview'

const api = vi.hoisted(() => ({ getMyAvatar:vi.fn(), uploadMyAvatar:vi.fn(), deleteMyAvatar:vi.fn() }))
vi.mock('@/api/user', () => api)
vi.mock('@/utils/avatarPreview', async original => {
  const real=await original<typeof import('@/utils/avatarPreview')>()
  return { avatarPreview:vi.fn(real.avatarPreview) }
})
const image = 'data:image/png;base64,aGVsbG8='
const result = (username:string, image:string|null) => ({code:0, data:{username,image}})

beforeEach(() => {
  vi.resetAllMocks()
  setActivePinia(createPinia())
  useAuthStore().setLogin('alice','小明')
})

it('预览和取消不写入，确认保存后才替换账号头像，恢复后清除图片', async () => {
  const auth=useAuthStore()
  const w=mount(SettingProfileCard, {props:{username:'alice',form:{nickname:'小明'},saving:false,email:'',loaded:true},
    global:{stubs:{SettingAccountEmail:true}}})
  api.uploadMyAvatar.mockResolvedValue(result('alice',image))
  api.deleteMyAvatar.mockResolvedValue(result('alice',null))
  const input=w.get('input[type=file]')
  const file=new File(['fixture'],'portrait.png',{type:'image/png'})
  const cropped=new File(['normalized'],'avatar.png',{type:'image/png'})
  vi.mocked(avatarPreview).mockResolvedValue({image,file:cropped})
  Object.defineProperty(input.element,'files',{value:[file]})
  await input.trigger('change'); await flushPromises()
  expect(w.get('img[alt="头像预览"]').attributes('src')).toBe(image)
  expect(api.uploadMyAvatar).not.toHaveBeenCalled()
  expect(auth.avatar).toBeNull()
  await w.findAll('button').find(b=>b.text()==='取消')!.trigger('click')
  expect(w.find('img[alt="头像预览"]').exists()).toBe(false)
  expect(api.uploadMyAvatar).not.toHaveBeenCalled()
  await input.trigger('change'); await flushPromises()
  await w.findAll('button').find(b=>b.text()==='保存头像')!.trigger('click'); await flushPromises()
  expect(api.uploadMyAvatar).toHaveBeenCalledExactlyOnceWith(cropped,'alice')
  expect(auth.avatar).toBe(image)
  expect(w.get('img[alt="自定义头像"]').attributes('src')).toBe(image)
  await w.get('.avatar-actions button').trigger('click'); await flushPromises()
  expect(api.deleteMyAvatar).toHaveBeenCalledExactlyOnceWith('alice')
  expect(auth.avatar).toBeNull()
  expect(w.get('.profile-avatar-picture').text()).toBe('小')
  w.unmount()
})

it('拒绝不支持的文件时保留原头像，不产生上传请求', async () => {
  api.getMyAvatar.mockResolvedValue(result('alice',image))
  const auth=useAuthStore(); await auth.loadAvatar()
  const w=mount(SettingProfileCard, {props:{username:'alice',form:{nickname:'小明'},saving:false,email:'',loaded:true},
    global:{stubs:{SettingAccountEmail:true}}})
  const input=w.get('input[type=file]')
  Object.defineProperty(input.element,'files',{value:[new File(['<svg/>'],'portrait.svg',{type:'image/svg+xml'})]})
  await input.trigger('change'); await flushPromises()
  expect(w.get('[role=alert]').text()).toContain('JPG 或 PNG')
  expect(auth.avatar).toBe(image)
  expect(api.uploadMyAvatar).not.toHaveBeenCalled()
  w.unmount()
})

it('旧的读取和退出前提交的上传不会覆盖最新头像或下一个账号',async () => {
  const auth=useAuthStore()
  let completeRead!: (v:ReturnType<typeof result>) => void
  api.getMyAvatar.mockReturnValue(new Promise(resolve => {completeRead=resolve}))
  const reading=auth.loadAvatar()
  api.uploadMyAvatar.mockResolvedValueOnce(result('alice',image))
  const file=new File(['x'],'x.png',{type:'image/png'})
  await auth.saveAvatar(file)
  completeRead(result('alice',null)); await reading
  expect(auth.avatar).toBe(image)
  let completeUpload!: (v:ReturnType<typeof result>) => void
  api.uploadMyAvatar.mockReturnValueOnce(new Promise(resolve => {completeUpload=resolve}))
  const writing=auth.saveAvatar(file)
  auth.clear(); auth.setLogin('bob')
  completeUpload(result('alice',image))
  expect(await writing).toBe(false)
  expect(auth.avatar).toBeNull()
  expect(auth.nickname).toBe('bob')
})

it('异步回填昵称不提交，输入后只保存一次，失败可原值重试', async () => {
  vi.useFakeTimers()
  const saveNickname = vi.fn().mockResolvedValueOnce(false).mockResolvedValue(true)
  const w = mount(SettingProfileCard, {props:{username:'alice',form:{nickname:''},saving:false,email:'',loaded:false,saveNickname}})
  try {
    await w.setProps({form:{nickname:'小明'},loaded:true})
    await vi.advanceTimersByTimeAsync(700)
    expect(saveNickname).not.toHaveBeenCalled()
    await w.get('#settingview-field-2').setValue('新昵称')
    await vi.advanceTimersByTimeAsync(700)
    expect(saveNickname).toHaveBeenCalledOnce()
    await w.findAll('button').find(b=>b.text()==='重试保存昵称')!.trigger('click')
    expect(saveNickname).toHaveBeenCalledTimes(2)
  } finally { w.unmount(); vi.useRealTimers() }
})
