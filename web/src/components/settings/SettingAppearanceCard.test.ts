import { mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
vi.mock('@/composables/useTheme',async()=>{const {ref}=await import('vue');return{useTheme:()=>({currentTheme:ref('sunny'),setTheme:vi.fn()})}})
import SettingAppearanceCard from './SettingAppearanceCard.vue'
it('保留 MiSans 许可链接但不声称当前使用该字体',()=>{
 const w=mount(SettingAppearanceCard)
 expect(w.find('[role="switch"]').exists()).toBe(false)
 const href=w.get('a').attributes('href') ?? ''
 for (const base of ['/', '/team-edition/']) {
   expect(new URL(href, 'https://example.test' + base).pathname).toBe(base+'fonts/misans/MiSans-License.pdf')
 }
 expect(w.text()).not.toContain('本软件使用小米 MiSans 字体')
 w.unmount()
})
