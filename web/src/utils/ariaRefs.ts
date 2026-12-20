/**
 * 清理指向不存在 id 的 ARIA 引用。
 *
 * <p>Element Plus 的抽屉 / 表单项会把 `aria-describedby` 指向自己内部的说明节点 id
 * （形如 `el-id-6087-3`）。这些节点在组件卸载或 teleport 收起后会被移出 DOM，
 * 属性却留在原处 —— 读屏软件会读到一条断掉的关联，无障碍检查也会报错。
 *
 * <p>为什么不在每次 DOM 变化时立刻扫：组件是分两次渲染的（先写属性、后插节点），
 * 立刻扫会把「节点还没插进来」误判成「引用已断」，反而把正常关联删掉。
 * 所以延迟到最后一次变动之后 800ms 再扫 —— 流式输出持续刷 DOM 时它只会在停顿后跑一次。
 */

const SETTLE_MS = 800

function brokenIds(el: Element, attr: string): string[] {
  const raw = el.getAttribute(attr)
  if (!raw) return []
  return raw.split(/\s+/).filter((id) => id && !document.getElementById(id))
}

/** 扫一遍全站，把无效引用整个去掉。返回清理条数（便于测试断言）。 */
export function pruneBrokenAriaRefs(root: ParentNode = document): number {
  let cleaned = 0
  for (const el of root.querySelectorAll('[aria-describedby],[aria-labelledby]')) {
    for (const attr of ['aria-describedby', 'aria-labelledby'] as const) {
      if (brokenIds(el, attr).length) {
        const valid = (el.getAttribute(attr) || '').split(/\s+/).filter(id => id && document.getElementById(id))
        if (valid.length) el.setAttribute(attr, valid.join(' '))
        else el.removeAttribute(attr)
        cleaned++
      }
    }
  }
  return cleaned
}

let started = false

/** 启动一次即可；重复调用无副作用。 */
export function startAriaRefCleanup(): void {
  if (started || typeof MutationObserver === 'undefined') return
  started = true

  let timer: number | null = null
  const schedule = () => {
    if (timer != null) window.clearTimeout(timer)
    timer = window.setTimeout(() => {
      timer = null
      try {
        pruneBrokenAriaRefs()
      } catch {
        // 清理失败不能影响页面本身
      }
    }, SETTLE_MS)
  }

  new MutationObserver(schedule).observe(document.body, { childList: true, subtree: true })
  schedule()
}
