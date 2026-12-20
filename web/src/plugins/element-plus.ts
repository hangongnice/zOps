/**
 * Element Plus 按需引入。
 *
 * 之前是 `app.use(ElementPlus)` 整包引入：Element Plus 的全部组件模块与整份
 * theme-chalk 都会进首屏 chunk（实测 JS 846KB + CSS 364KB，这两项加起来就是
 * 首屏体积的大头）。但模板里实际只用到 14 个组件，没必要整包背走。
 *
 * 这里改成显式注册用到的组件，并按组件引入样式。三点说明：
 *
 *  1. 模板组件样式由 vite.config.ts 的 elementStyles 按实际用量加载，
 *     命令式消息样式在 main.ts 引入，单测不需要解析组件库样式入口。
 *  2. `ElMessage` / `ElMessageBox` 是命令式 API，不出现在模板里，所以单独导出；
 *     页面统一从本文件引入，这样任何一处都不会再碰 element-plus 的桶文件。
 *  3. 中文语言包靠 `el-config-provider` 注入（见 App.vue），这是按需引入下
 *     保留 `app.use(ElementPlus, { locale })` 语言包能力的官方做法。
 *
 * 新增组件时要同步两处：下面的组件清单，以及 main.ts 里的样式引入。
 */
import type { App } from 'vue'
import { defineAsyncComponent } from 'vue'

import { ElAlert } from 'element-plus/es/components/alert/index'
import { ElBadge } from 'element-plus/es/components/badge/index'
import { ElButton, ElButtonGroup } from 'element-plus/es/components/button/index'
import { ElCard } from 'element-plus/es/components/card/index'
import { ElCheckbox, ElCheckboxGroup } from 'element-plus/es/components/checkbox/index'
import { ElConfigProvider } from 'element-plus/es/components/config-provider/index'
const ElDatePicker = defineAsyncComponent(async () => {
  await import('element-plus/es/components/date-picker/style/css')
  return (await import('element-plus/es/components/date-picker/index')).ElDatePicker
})
import { ElDescriptions, ElDescriptionsItem } from 'element-plus/es/components/descriptions/index'
import { ElDialog } from 'element-plus/es/components/dialog/index'
import { ElDivider } from 'element-plus/es/components/divider/index'
import { ElDrawer } from 'element-plus/es/components/drawer/index'
import { ElDropdown, ElDropdownItem, ElDropdownMenu } from 'element-plus/es/components/dropdown/index'
import { ElEmpty } from 'element-plus/es/components/empty/index'
import { ElForm, ElFormItem } from 'element-plus/es/components/form/index'
import { ElInput } from 'element-plus/es/components/input/index'
import { ElInputNumber } from 'element-plus/es/components/input-number/index'
// v-loading 是**指令**，不走 app.component 注册 —— 必须单独挂上，
// 否则模板里的 v-loading 会静默失效（编译得过、页面不报错、遮罩永远不出现）。
import { ElLoading } from 'element-plus/es/components/loading/index'
import { ElOption, ElOptionGroup, ElSelect } from 'element-plus/es/components/select/index'
import { ElPagination } from 'element-plus/es/components/pagination/index'
import { ElProgress } from 'element-plus/es/components/progress/index'
import { ElPopover } from 'element-plus/es/components/popover/index'
import { ElRadio, ElRadioButton, ElRadioGroup } from 'element-plus/es/components/radio/index'
import { ElSwitch } from 'element-plus/es/components/switch/index'
const ElTable = defineAsyncComponent(async () => {
  await import('element-plus/es/components/table/style/css')
  return (await import('element-plus/es/components/table/index')).ElTable
})
const ElTableColumn = defineAsyncComponent(async () => {
  await import('element-plus/es/components/table-column/style/css')
  return (await import('element-plus/es/components/table/index')).ElTableColumn
})
import { ElTag } from 'element-plus/es/components/tag/index'
import { ElTooltip } from 'element-plus/es/components/tooltip/index'
import { ElUpload } from 'element-plus/es/components/upload/index'
import { ElMessage as ElMessageApi } from 'element-plus/es/components/message/index'

// 命令式 API：ElMessage / ElMessageBox 不进模板，单独导出供页面引用。
//
// 反馈气泡统一 2.5 秒后自动消失：在这里包一层默认参数，调用方照旧写
// ElMessage.success('…')，不用每处记得传 duration。若某处确实要自定义，
// 传对象参数即可覆盖（对象的展开在 duration 之后）。
type MessageArg = string | Record<string, unknown>
type MessageMethod = (arg: MessageArg) => unknown

function withFeedbackTimeout(fn: MessageMethod): MessageMethod {
  return (arg) =>
    fn(typeof arg === 'string' ? { message: arg, duration: 2500 } : { duration: 2500, ...arg })
}

export const ElMessage = Object.assign(
  withFeedbackTimeout(ElMessageApi as unknown as MessageMethod),
  {
    success: withFeedbackTimeout(ElMessageApi.success as unknown as MessageMethod),
    warning: withFeedbackTimeout(ElMessageApi.warning as unknown as MessageMethod),
    info: withFeedbackTimeout(ElMessageApi.info as unknown as MessageMethod),
    error: withFeedbackTimeout(ElMessageApi.error as unknown as MessageMethod),
    closeAll: ElMessageApi.closeAll,
  },
)

export { ElMessageBox } from 'element-plus/es/components/message-box/index'

/**
 * 模板里用到的组件清单。
 *
 * 名字用注册名（ElXxx），模板里写 kebab-case（<el-alert>）即可 —— Vue 会自动
 * 在驼峰与短横线之间做匹配，不需要另外登记别名。
 */
const components = {
  ElAlert,
  ElBadge,
  ElButton,
  ElButtonGroup,
  ElCard,
  ElCheckbox,
  ElCheckboxGroup,
  ElConfigProvider,
  ElDatePicker,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDivider,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElInput,
  ElInputNumber,
  ElOption,
  ElOptionGroup,
  ElPagination,
  ElProgress,
  ElPopover,
  ElRadio,
  ElRadioButton,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  ElUpload,
}

export function installElementPlus(app: App) {
  for (const [name, comp] of Object.entries(components)) {
    app.component(name, comp)
  }
  // 局部表格和需要阻止重复操作的步骤仍使用 v-loading。
  app.directive('loading', ElLoading.directive)
}
