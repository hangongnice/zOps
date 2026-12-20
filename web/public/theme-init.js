/* 阻塞式加载这一小段本地脚本，在应用和样式加载前恢复背景，避免深色首屏闪白。 */
(function () {
  var palettes = {
    prism: { sunny: '#f3f6fa', night: '#101115' },
    tide: { sunny: '#f2f6fb', night: '#0d1117' }
  };
  var skin = 'prism';
  try {
    var choice = localStorage.getItem('aiops.skin');
    if (Object.prototype.hasOwnProperty.call(palettes, choice)) skin = choice;
  } catch (_) {}
  var palette = palettes[skin];
  var id = 'sunny';
  try { if (skin === 'prism' && window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) id = 'night'; } catch (_) {}
  try {
    var saved = localStorage.getItem(skin === 'prism' ? 'aiops.theme' : 'aiops.theme.' + skin);
    if (saved) id = Object.prototype.hasOwnProperty.call(palette, saved) ? saved : 'sunny';
  } catch (_) {}
  document.documentElement.dataset.skin = skin;
  document.documentElement.dataset.theme = id;
  document.documentElement.style.colorScheme = id === 'night' ? 'dark' : 'light';
  document.documentElement.style.backgroundColor = palette[id];
  /* 同步浏览器主题颜色。 */
  try {
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', palette[id]);
  } catch (_) {}
})();
