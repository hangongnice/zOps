import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

test('Android 普通与圆形自适应图标使用白色 Z 和品牌蓝背景', () => {
  const xml = (name) => readFileSync('android/app/src/main/res/' + name + '.xml', 'utf8')
  for (const name of ['ic_launcher', 'ic_launcher_round']) {
    const icon = xml('mipmap-anydpi-v26/' + name)
    assert.match(icon, /<foreground\s+android:drawable="@mipmap\/ic_launcher_foreground"/)
    assert.match(icon, /<background\s+android:drawable="@color\/ic_launcher_background"/)
  }
  assert.match(xml('values/styles'), /name="windowSplashScreenAnimatedIcon">@mipmap\/ic_launcher</)
  assert.match(xml('values/ic_launcher_background'), /name="ic_launcher_background">\s*#005eeb\s*</i)
})
