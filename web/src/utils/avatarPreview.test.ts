import { afterEach, expect, it, vi } from 'vitest'
import { avatarPreview } from './avatarPreview'

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

it('格式、实际签名或大小不合格的选图无法进入预览', async () => {
  await expect(avatarPreview(new File(['<svg/>'],'a.svg',{type:'image/svg+xml'}))).rejects.toThrow('JPG 或 PNG')
  await expect(avatarPreview(new File(['<svg/>'],'a.png',{type:'image/png'}))).rejects.toThrow('文件内容')
  await expect(avatarPreview(new File([new Uint8Array(2*1024*1024+1)],'a.png',{type:'image/png'}))).rejects.toThrow('2 MiB')
})
it('宽图以正中央的正方形为源，只返回用户看到的 PNG 像素', async () => {
  class LocalImage {
    naturalWidth=400
    naturalHeight=200
    onload?: () => void
    set src(_:string) { queueMicrotask(()=>this.onload?.()) }
  }
  vi.stubGlobal('Image',LocalImage)
  const drawImage=vi.fn()
  vi.spyOn(HTMLCanvasElement.prototype,'getContext').mockReturnValue({drawImage} as unknown as CanvasRenderingContext2D)
  vi.spyOn(HTMLCanvasElement.prototype,'toBlob').mockImplementation(cb => cb(new Blob(['normalized'],{type:'image/png'})))
  vi.spyOn(HTMLCanvasElement.prototype,'toDataURL').mockReturnValue('data:image/png;base64,bm9ybWFsaXplZA==')
  const source=new File([new Uint8Array([255,216,255,0])],'wide.jpg',{type:'image/jpeg'})
  const preview=await avatarPreview(source)
  expect(drawImage).toHaveBeenCalledWith(expect.any(LocalImage),100,0,200,200,0,0,160,160)
  expect(preview.image).toContain('data:image/png;base64,')
  expect(preview.file.type).toBe('image/png')
  expect(preview.file.name).toBe('avatar.png')
})
