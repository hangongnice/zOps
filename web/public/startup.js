/* 独立于入口模块。即使模块或首屏分包没下载成功，也能给出恢复入口。 */
(function () {
  var box = document.getElementById('startup')
  var message = document.getElementById('startup-message')
  var button = document.getElementById('startup-retry')
  var key = 'zops.startup.retry.' + document.baseURI
  var handled = false
  var slow = setTimeout(function () {
    if (!box.isConnected || handled) return
    message.textContent = '加载时间较长，请检查网络或重新加载。'
    button.hidden = false
  }, 12000)
  button.addEventListener('click', function () { location.reload() })

  function failed() {
    if (!box.isConnected || handled) return
    handled = true
    clearTimeout(slow)
    // 仅首屏允许自动重试。持续失败或无法存储标记时，保留人工操作入口。
    try {
      var now = Date.now()
      var previous = Number(sessionStorage.getItem(key))
      if (!previous || now - previous > 60000) {
        sessionStorage.setItem(key, String(now))
        message.textContent = '页面资源未能加载，正在重试…'
        location.reload()
        return
      }
    } catch (_) {}
    message.textContent = '工作台资源加载失败，请检查网络后重新加载。'
    button.hidden = false
  }
  function entryError(event) {
    if (event.target && event.target.tagName === 'SCRIPT' && event.target.type === 'module') failed()
  }
  window.addEventListener('error', entryError, true)
  window.addEventListener('vite:preloadError', failed)
  window.addEventListener('zops:startup-failed', failed)
  window.addEventListener('zops:started', function () {
    clearTimeout(slow)
    window.removeEventListener('error', entryError, true)
    window.removeEventListener('vite:preloadError', failed)
    window.removeEventListener('zops:startup-failed', failed)
  }, { once: true })
})()
