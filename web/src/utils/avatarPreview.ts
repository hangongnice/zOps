const side = 160

/** 只把预览过的正方形像素交给服务端，JPEG 方向由浏览器图像解码器处理。 */
export async function avatarPreview(file: File): Promise<{image:string; file:File}> {
  if (!['image/png','image/jpeg'].includes(file.type)) throw new Error('请选择 JPG 或 PNG 图片')
  if (file.size > 2 * 1024 * 1024) throw new Error('头像文件不能超过 2 MiB')
  const data = await new Promise<string>((resolve,reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result))
    reader.onerror = () => reject(new Error('无法读取文件，请重新选择'))
    reader.readAsDataURL(file)
  })
  const expected = file.type === 'image/png' ? [137,80,78,71,13,10,26,10] : [255,216,255]
  const prefix = atob(data.slice(data.indexOf(',') + 1).slice(0, 12))
  if (!expected.every((byte,index) => prefix.charCodeAt(index) === byte)) throw new Error('文件内容与图片类型不一致')
  const img = new Image()
  await new Promise<void>((resolve,reject) => {
    img.onload = () => resolve()
    img.onerror = () => reject(new Error('图片解码失败，请选择完整的 JPG 或 PNG 文件'))
    img.src = data
  })
  const {naturalWidth: width, naturalHeight: height} = img
  if (!width || !height || width > 4096 || height > 4096) throw new Error('头像图片的最长边不能超过 4096 像素')
  const edge = Math.min(width,height)
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = side
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('当前浏览器无法生成头像预览')
  ctx.imageSmoothingQuality = 'high'
  ctx.drawImage(img, (width-edge)/2, (height-edge)/2, edge, edge, 0, 0, side, side)
  const blob = await new Promise<Blob>((resolve,reject) => {
    canvas.toBlob(value => value ? resolve(value) : reject(new Error('无法生成头像预览')), 'image/png')
  })
  return {image:canvas.toDataURL('image/png'), file:new File([blob],'avatar.png',{type:'image/png'})}
}
