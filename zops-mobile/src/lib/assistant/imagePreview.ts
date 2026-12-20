/** 只将缩略图转为 base64，原始大文件使用 Blob URL，释放后不占用 JS 字符串。 */
export async function imagePreview(file: File): Promise<string> {
  const url = URL.createObjectURL(file)
  try {
    const img = new Image()
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve()
      img.onerror = () => reject(new Error('图片预览生成失败'))
      img.src = url
    })
    const scale = Math.min(1, 1600 / Math.max(img.naturalWidth || img.width, img.naturalHeight || img.height))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round((img.naturalWidth || img.width) * scale))
    canvas.height = Math.max(1, Math.round((img.naturalHeight || img.height) * scale))
    const context = canvas.getContext('2d')
    if (!context) throw new Error('无法生成图片预览')
    context.fillStyle = '#fff'
    context.fillRect(0, 0, canvas.width, canvas.height)
    context.drawImage(img, 0, 0, canvas.width, canvas.height)
    return canvas.toDataURL('image/jpeg', 0.78)
  } finally {
    URL.revokeObjectURL(url)
  }
}
