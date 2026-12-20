/**
 * 模块页签的数据形状。
 *
 * <p>从 `ModuleTabs.vue` 拆出来：`<script setup>` 里不能出现 ES 模块导出
 * （`export type` 也算），Vue 编译器会直接报
 * `<script setup> cannot contain ES module exports`。页面需要引用这个类型时
 * 从这里 import，组件本身只负责渲染。
 */
export type ModuleTab = {
  key: string
  label: string
  /** 角标数字；0 与 undefined 都不显示 */
  count?: number
  disabled?: boolean
}
