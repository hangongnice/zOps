<script lang="ts">
export interface WorkspaceNavGroup {
  title: string
  items: string[][]
  teamOnly?: boolean
  children?: WorkspaceNavGroup[]
}
</script>

<script setup lang="ts">
import '@/styles/pages/classic-nav.css'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import ExpertIcon from '@/components/ExpertIcon.vue'
import NavIcon from '@/components/NavIcon.vue'

const props = defineProps<{
  groups: WorkspaceNavGroup[]
  activePage: unknown
  icons: Record<string, string>
  /** 不归任何分类的置顶入口（目前是"总览"），没有标题、不可折叠 */
  pinned?: string[][]
  /** 单独放在最下面的入口（终端），不属于任何分组 */
  bottom?: string[][]
  /** 导航项右侧的未读角标：pageName -> 数量。 */
  badges?: Record<string, number>
  /** 来自路由版本声明的团队专属入口。 */
  teamPages?: string[]
  /** 侧栏收起时，分组点击改为弹出子菜单。 */
  collapsed?: boolean
  /** 用户尚未手动记忆折叠偏好时，默认展开的分组名（团队版默认展开「团队版」）。 */
  defaultExpanded?: string
}>()

const emit = defineEmits<{ navigate: [name: string]; expand: []; search: [] }>()

const STORAGE_KEY = 'aiops.navGroupsExpanded.v1'

function leafItems(group: WorkspaceNavGroup): string[][] {
  return [...group.items, ...(group.children?.flatMap(leafItems) ?? [])]
}

function groupKey(group: WorkspaceNavGroup): string {
  return group.title || leafItems(group).map((item) => item[0]).join(',')
}

function normalizeExpanded(raw: unknown): string[] | null {
  if (!Array.isArray(raw)) return null
  const names = raw.filter((x): x is string => typeof x === 'string' && x.length > 0)
  if (names.length === 0) return []
  if (!props.groups.length) return names.slice(0, 2)
  const [first, second] = names
  const top = props.groups.find((g) => g.title === first)
  if (top && second && top.children?.some((child) => child.title === second)) {
    return [first, second]
  }
  // 手风琴：旧记录里同时开着多个同级分组时只保留最后一个有效顶层分组
  for (let i = names.length - 1; i >= 0; i -= 1) {
    const title = names[i]!
    if (props.groups.some((g) => g.title === title)) return [title]
  }
  return null
}

function loadExpanded(): string[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (raw !== null) {
      const normalized = normalizeExpanded(JSON.parse(raw))
      if (normalized !== null) return normalized
    }
  } catch {
    // 本地存储不可用就走默认值
  }
  return props.defaultExpanded ? [props.defaultExpanded] : []
}

const expandedGroups = ref<string[]>(loadExpanded())
watch([() => props.groups, () => props.defaultExpanded], () => {
  // 版本与权限异步加载后，按最终菜单结构重新恢复用户的展开偏好。
  expandedGroups.value = loadExpanded()
})

/** 分组是否展开：没有标题的分组（单独功能）永远展开。 */
function isOpen(group: { title: string }, parentTitle?: string) {
  if (!group.title) return true
  if (parentTitle) {
    return expandedGroups.value[0] === parentTitle && expandedGroups.value[1] === group.title
  }
  return expandedGroups.value[0] === group.title
}

function containsActive(group: WorkspaceNavGroup): boolean {
  return group.items.some((item) => item[0] === props.activePage)
    || (group.children?.some((child) => containsActive(child)) ?? false)
}

function setExpanded(next: string[]) {
  expandedGroups.value = next
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(next))
  } catch {
    // 本地存储不可用就只在本次会话生效
  }
}

function toggle(group: { title: string }, parentTitle?: string) {
  if (parentTitle) {
    if (expandedGroups.value[0] === parentTitle && expandedGroups.value[1] === group.title) {
      setExpanded([parentTitle])
      return
    }
    // 同一父分类下的二级分类互斥展开，同时保持父分类打开
    setExpanded([parentTitle, group.title])
    return
  }
  if (expandedGroups.value[0] === group.title) {
    setExpanded([])
    return
  }
  // 一次只展开一个分组：侧栏高度有限，多个同时展开会把下面的入口顶走
  setExpanded([group.title])
}

/**
 * 跳到某个分组里的页面时，不再自动展开那一组。
 *
 * <p>原来是「跳到哪页就展开哪组」，结果一进诊断台 AI 运维就被撑开，
 * 五个子项把下面的入口全部往下顶，侧栏又要滚。分组标题本身在展开时
 * 会带上选中高亮（containsActive），所以「我在哪一栏」仍然看得出来。
 *
 * <p>只保留一个例外：用户主动点了分组里的项（点击必然已经展开过），
 * 这时不需要再额外处理。
 */
const groupList = computed(() => props.groups)
function isTeamPage(name?: string): boolean {
  return props.teamPages?.includes(name || '') ?? false
}
function isTeamGroup(group: WorkspaceNavGroup): boolean {
  const items = leafItems(group)
  return Boolean(group.title) && (group.teamOnly === true || (items.length > 0 && items.every(item => isTeamPage(item[0]))))
}
function itemTitle(item: string[]) {
  return isTeamPage(item[0]) ? `${item[1]} · 团队版专属` : item[1]
}

/** 分组图标：默认用填充风格图形；AI 相关的分组用自绘的 star 标记。 */
const GROUP_ICONS: Record<string, string> = {
  网站: 'website',
  工作区: 'appstore',
  资产与执行: 'host',
  'AI 协作': 'expert:ai-ops',
  AI: 'expert:ai-ops',
  知识与记录: 'log',
  系统: 'config',
  资产: 'host',
  运维对象: 'host',
  监控与审计: 'monitor',
  // 运维为主的四个分组
  运维监控: 'monitor',
  基础设施: 'host',
  运维工具: 'toolbox',
  'AI 运维': 'expert:ai-ops',
  数据库: 'database',
  平台治理: 'appstore',
  权限与账号: 'config',
  团队协作: 'diagnose-team',
  团队版: 'diagnose-team',
  通用功能: 'toolbox',
}

/** 分组图标用自绘描边图形（ExpertIcon），其余用填充图形（NavIcon）。 */
function isExpertGlyph(title: string) {
  return (GROUP_ICONS[title] || '').startsWith('expert:')
}

function groupIcon(title: string) {
  return (GROUP_ICONS[title] || 'appstore').replace('expert:', '')
}

const groupEls = new Map<string, HTMLElement>()
function setGroupEl(key: string, el: unknown) {
  if (el) groupEls.set(key, el as HTMLElement)
  else groupEls.delete(key)
}
async function syncGroupHeights() {
  await nextTick()
  groupList.value.forEach((g, gi) => {
    const el = groupEls.get(String(gi))
    const baseHeight = el ? el.scrollHeight : 0
    let childDelta = 0
    if (g.children?.length) {
      g.children.forEach((child, ci) => {
        const childEl = groupEls.get(`${gi}:${ci}`)
        if (!childEl) return
        if (!child.title) {
          childEl.style.maxHeight = 'none'
          return
        }
        const open = isOpen(child, g.title)
        const before = childEl.offsetHeight
        if (open) {
          const target = childEl.scrollHeight
          if (childEl.style.maxHeight !== 'none') {
            childEl.style.maxHeight = `${target}px`
          }
          childDelta += target - before
        } else {
          if (childEl.style.maxHeight === 'none') {
            childEl.style.maxHeight = `${childEl.scrollHeight}px`
            void childEl.offsetHeight
          }
          childEl.style.maxHeight = '0px'
          childDelta -= before
        }
      })
    }
    if (!el) return
    if (!g.title) {
      el.style.maxHeight = 'none'
      return
    }
    if (isOpen(g)) {
      if (el.style.maxHeight !== 'none') {
        const target = Math.max(0, baseHeight + childDelta)
        el.style.maxHeight = `${target}px`
      }
    } else {
      if (el.style.maxHeight === 'none') {
        el.style.maxHeight = `${el.scrollHeight}px`
        void el.offsetHeight
      }
      el.style.maxHeight = '0px'
    }
  })
}
function onGroupTransitionEnd(event: TransitionEvent, group: { title: string }, parentTitle?: string) {
  if (event.target !== event.currentTarget || event.propertyName !== 'max-height') return
  if (group.title && isOpen(group, parentTitle)) {
    ;(event.currentTarget as HTMLElement).style.maxHeight = 'none'
  }
}
onMounted(() => { void syncGroupHeights() })
watch(expandedGroups, () => { void syncGroupHeights() })
watch(groupList, () => { void syncGroupHeights() }, { flush: 'post' })
watch(() => props.collapsed, (collapsed) => {
  if (!collapsed) void syncGroupHeights()
}, { flush: 'post' })


// ==================== 收起侧栏的子菜单浮层 ====================
const flyout = ref<{
  title: string
  left: number
  top: number
  items: string[][]
  children?: WorkspaceNavGroup[]
  teamOnly?: boolean
} | null>(null)
const flyoutExpanded = ref<string | null>(null)

function closeFlyout() {
  flyout.value = null
  flyoutExpanded.value = null
}

function openFlyout(group: WorkspaceNavGroup, event: MouseEvent) {
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const activeChild = group.children?.find((child) => Boolean(child.title) && containsActive(child))
  flyoutExpanded.value = activeChild?.title ?? null
  const visibleRows = group.children?.length
    ? group.children.reduce(
      (sum, child) => sum + (child.title ? 1 + (child.title === flyoutExpanded.value ? child.items.length : 0) : child.items.length),
      0,
    )
    : group.items.length
  const top = Math.min(Math.max(8, rect.top), Math.max(8, window.innerHeight - 8 - 40 - visibleRows * 34))
  flyout.value = {
    title: group.title,
    left: rect.right + 10,
    top,
    items: group.items,
    children: group.children,
    teamOnly: group.teamOnly,
  }
}
function toggleFlyoutChild(title: string) {
  flyoutExpanded.value = flyoutExpanded.value === title ? null : title
}
function onGroupClick(group: WorkspaceNavGroup, event: MouseEvent) {
  if (props.collapsed && group.title) {
    if (flyout.value?.title === group.title) {
      closeFlyout()
    } else {
      openFlyout(group, event)
    }
    return
  }
  toggle(group)
}
/**
 * 点击任意导航项的统一出口。
 *
 * <p>离开当前分类时把它收起来：否则用户点开「系统」后再点「容器」，
 * 系统那一栏还张着，后面的入口被顶到下面，侧栏看起来像没响应。
 *
 * <p>唯独点的是这一组自己的子项时不动它 —— 用户还在本栏里换页面，
 * 收起来等于把刚看清的列表抽走，还得再展开一次才能点下一个。
 */
function navigateTo(name: string, fromGroup?: string, parentTitle?: string) {
  if (parentTitle) {
    if (fromGroup) {
      const stayOpen = expandedGroups.value[0] === parentTitle && expandedGroups.value[1] === fromGroup
      if (!stayOpen) setExpanded([parentTitle, fromGroup])
    } else if (expandedGroups.value[0] === parentTitle && expandedGroups.value.length > 1) {
      // 点击父分类内的平铺入口时，只收起二级子分类，保持父分类展开
      setExpanded([parentTitle])
    }
  } else {
    const stayOpen = Boolean(fromGroup) && expandedGroups.value[0] === fromGroup
    if (!stayOpen && expandedGroups.value.length) setExpanded([])
  }
  emit('navigate', name)
}

function navigateFromFlyout(name: string, groupTitle?: string, parentTitle?: string) {
  closeFlyout()
  navigateTo(name, groupTitle, parentTitle)
}
function onDocPointerDown(event: PointerEvent) {
  const target = event.target as HTMLElement | null
  if (!target) return
  if (target.closest('.nav-flyout') || target.closest('.group-toggle')) return
  closeFlyout()
}
onMounted(() => { document.addEventListener('pointerdown', onDocPointerDown) })
onBeforeUnmount(() => { document.removeEventListener('pointerdown', onDocPointerDown) })

</script>

<template>
  <nav class="workspace-nav"  :class="{ 'is-collapsed': collapsed }" aria-label="工作区导航">
    <div v-if="pinned && pinned.length" class="workspace-nav-pinned">
      <button
        v-for="item in pinned"
        :key="item[0]"
        class="workspace-nav-link"
        :class="{ active: activePage === item[0], 'is-team-scope': isTeamPage(item[0]) }"
        :aria-label="item[1]"
        :title="itemTitle(item)"
        :aria-current="activePage === item[0] ? 'page' : undefined"
        @click="navigateTo(item[0]!)"
      >
        <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="18" /><span class="nav-label">{{ item[1] }}</span>
        <span v-if="isTeamPage(item[0])" class="nav-edition-tag" aria-hidden="true">团队</span>
      </button>
    </div>
    <section
      v-for="(group, gi) in groupList"
      :key="groupKey(group)"
      :class="{ 'is-plain': !group.title, 'is-team-group': isTeamGroup(group), 'has-children': Boolean(group.children?.length) }"
    >
      <h2 v-if="group.title">
        <button
          class="group-toggle"
          :class="{ 'is-active': containsActive(group), 'is-team-scope': isTeamGroup(group) }"
          :aria-label="group.title"
          :title="isTeamGroup(group) ? group.title + ' · 团队版专属' : group.title"
          :aria-expanded="isOpen(group)"
          @click="onGroupClick(group, $event)"
        >
          <ExpertIcon v-if="isExpertGlyph(group.title)" :name="groupIcon(group.title)" color="currentColor" :size="18" />
          <NavIcon v-else :name="groupIcon(group.title)" :size="18" />
          <span class="group-title">{{ group.title }}</span>
          <span v-if="isTeamGroup(group) && group.title !== '团队版'" class="nav-edition-tag" aria-hidden="true">团队</span>
          <span v-else-if="(group.title === '团队版' || group.title === '通用功能') && !collapsed" class="group-count" aria-hidden="true">{{ leafItems(group).length }}</span>
          <svg
            :class="['group-chevron', { open: isOpen(group) }]"
            viewBox="0 0 24 24" width="12" height="12" fill="none"
            stroke="currentColor" stroke-width="2.2" stroke-linecap="round"
            stroke-linejoin="round" aria-hidden="true"
          >
            <path d="M6 9l6 6 6-6" />
          </svg>
        </button>
      </h2>
      <div
        :ref="(el) => setGroupEl(String(gi), el)"
        class="group-items"
        :class="{ open: isOpen(group) }"
        :inert="Boolean(group.title) && !isOpen(group)"
        :aria-hidden="group.title && !isOpen(group) ? true : undefined"
        @transitionend="onGroupTransitionEnd($event, group)"
      >
        <button
          v-for="item in group.items"
          :key="item[0]"
          class="workspace-nav-link"
          :class="{ active: activePage === item[0], 'is-team-scope': isTeamPage(item[0]) }"
          :aria-label="item[1]"
          :title="itemTitle(item)"
          :aria-current="activePage === item[0] ? 'page' : undefined"
          @click="navigateTo(item[0]!, group.title)"
        >
          <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="18" /><span class="nav-label">{{ item[1] }}</span>
          <span v-if="isTeamPage(item[0]) && !isTeamGroup(group)" class="nav-edition-tag" aria-hidden="true">团队</span>
          <span v-if="badges?.[item[0]!]" class="nav-badge">
            {{ badges[item[0]!]! > 99 ? '99+' : badges[item[0]!] }}
          </span>
        </button>

        <section
          v-for="(child, ci) in group.children"
          :key="groupKey(child)"
          class="nav-subgroup"
          :class="{ 'is-plain': !child.title, 'is-team-group': isTeamGroup(child) }"
        >
          <h3 v-if="child.title" class="subgroup-heading">
            <button
              type="button"
              class="group-toggle subgroup-toggle"
              :class="{ 'is-active': containsActive(child), 'is-team-scope': isTeamGroup(child) }"
              :aria-label="child.title"
              :title="isTeamGroup(child) ? child.title + ' · 团队版专属' : child.title"
              :aria-expanded="isOpen(child, group.title)"
              @click="toggle(child, group.title)"
            >
              <ExpertIcon v-if="isExpertGlyph(child.title)" :name="groupIcon(child.title)" color="currentColor" :size="18" />
              <NavIcon v-else :name="groupIcon(child.title)" :size="18" />
              <span class="group-title">{{ child.title }}</span>
              <svg
                :class="['group-chevron', { open: isOpen(child, group.title) }]"
                viewBox="0 0 24 24" width="12" height="12" fill="none"
                stroke="currentColor" stroke-width="2.2" stroke-linecap="round"
                stroke-linejoin="round" aria-hidden="true"
              >
                <path d="M6 9l6 6 6-6" />
              </svg>
            </button>
          </h3>
          <div
            :ref="(el) => setGroupEl(`${gi}:${ci}`, el)"
            class="group-items"
            :class="{ open: isOpen(child, group.title) }"
            :inert="Boolean(child.title) && !isOpen(child, group.title)"
            :aria-hidden="child.title && !isOpen(child, group.title) ? true : undefined"
            @transitionend="onGroupTransitionEnd($event, child, group.title)"
          >
            <button
              v-for="item in child.items"
              :key="item[0]"
              type="button"
              class="workspace-nav-link"
              :class="{ active: activePage === item[0], 'is-team-scope': isTeamPage(item[0]) }"
              :aria-label="item[1]"
              :title="itemTitle(item)"
              :aria-current="activePage === item[0] ? 'page' : undefined"
              @click="navigateTo(item[0]!, child.title, group.title)"
            >
              <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="18" /><span class="nav-label">{{ item[1] }}</span>
              <span v-if="isTeamPage(item[0]) && !isTeamGroup(child)" class="nav-edition-tag" aria-hidden="true">团队</span>
              <span v-if="badges?.[item[0]!]" class="nav-badge">
                {{ badges[item[0]!]! > 99 ? '99+' : badges[item[0]!] }}
              </span>
            </button>
          </div>
        </section>
      </div>
    </section>

    <div v-if="bottom && bottom.length" class="workspace-nav-bottom">
      <button
        v-for="item in bottom"
        :key="item[0]"
        class="workspace-nav-link"
        :class="{ active: activePage === item[0], 'is-team-scope': isTeamPage(item[0]) }"
        :aria-label="item[1]"
        :title="itemTitle(item)"
        :aria-current="activePage === item[0] ? 'page' : undefined"
        @click="navigateTo(item[0]!)"
      >
        <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="18" /><span class="nav-label">{{ item[1] }}</span>
        <span v-if="isTeamPage(item[0])" class="nav-edition-tag" aria-hidden="true">团队</span>
      </button>
    </div>
  </nav>
  <Teleport to="body">
    <Transition name="menu-pop">
      <div
        v-if="flyout"
        class="nav-flyout"
        :style="{ left: `${flyout.left}px`, top: `${flyout.top}px` }"
      >
        <div class="nav-flyout-title">
          <span>{{ flyout.title }}</span>
          <span v-if="isTeamGroup(flyout) && flyout.title !== '团队版'" class="nav-edition-tag" aria-hidden="true">团队</span>
        </div>
        <button
          v-for="item in flyout.items"
          :key="item[0]"
          class="nav-flyout-item"
          :aria-label="item[1]"
          :title="itemTitle(item)"
          @click="navigateFromFlyout(item[0]!, flyout.title)"
        >
          <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="15" />
          <span>{{ item[1] }}</span>
          <span v-if="isTeamPage(item[0]) && !isTeamGroup(flyout)" class="nav-edition-tag" aria-hidden="true">团队</span>
          <span v-if="badges?.[item[0]!]" class="nav-flyout-badge">{{ badges[item[0]!] }}</span>
        </button>
        <template v-for="child in flyout.children" :key="groupKey(child)">
          <template v-if="!child.title">
            <button
              v-for="item in child.items"
              :key="item[0]"
              type="button"
              class="nav-flyout-item"
              :class="{ active: activePage === item[0] }"
              :aria-label="item[1]"
              :title="itemTitle(item)"
              @click="navigateFromFlyout(item[0]!, '', flyout.title)"
            >
              <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="15" />
              <span>{{ item[1] }}</span>
              <span v-if="badges?.[item[0]!]" class="nav-flyout-badge">{{ badges[item[0]!] }}</span>
            </button>
          </template>
          <div v-else class="nav-flyout-subgroup">
            <button
              type="button"
              class="nav-flyout-group-toggle"
              :class="{ 'is-active': containsActive(child) }"
              :aria-label="child.title"
              :aria-expanded="flyoutExpanded === child.title"
              @click="toggleFlyoutChild(child.title)"
            >
              <ExpertIcon v-if="isExpertGlyph(child.title)" :name="groupIcon(child.title)" color="currentColor" :size="15" />
              <NavIcon v-else :name="groupIcon(child.title)" :size="15" />
              <span class="nav-flyout-group-label">{{ child.title }}</span>
              <svg
                :class="['group-chevron', { open: flyoutExpanded === child.title }]"
                viewBox="0 0 24 24" width="11" height="11" fill="none"
                stroke="currentColor" stroke-width="2.2" stroke-linecap="round"
                stroke-linejoin="round" aria-hidden="true"
              >
                <path d="M6 9l6 6 6-6" />
              </svg>
            </button>
            <div v-if="flyoutExpanded === child.title" class="nav-flyout-subitems">
              <button
                v-for="item in child.items"
                :key="item[0]"
                type="button"
                class="nav-flyout-item is-sub"
                :class="{ active: activePage === item[0] }"
                :aria-label="item[1]"
                :title="itemTitle(item)"
                @click="navigateFromFlyout(item[0]!, child.title, flyout.title)"
              >
                <ExpertIcon :name="icons[item[0]!] || 'app'" color="currentColor" :size="14" />
                <span>{{ item[1] }}</span>
                <span v-if="badges?.[item[0]!]" class="nav-flyout-badge">{{ badges[item[0]!] }}</span>
              </button>
            </div>
          </div>
        </template>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
/* 版本标记与选中、未读状态分开：浅蓝方标表示团队场景。 */
.workspace-nav .is-team-scope { gap: 6px; }
/* 180px侧栏内给五字标题留足宽度；「团队版」本身已不显示角标，保持常规 flex 对齐。 */
.workspace-nav:not(.is-collapsed) .group-toggle.is-team-scope:has(.nav-edition-tag) {
  display: grid;
  grid-template-columns: 25px minmax(0, 1fr) 20px 10px;
  column-gap: 2px;
  padding-left: 20px;
  padding-right: 10px;
}
.workspace-nav:not(.is-collapsed) .group-toggle.is-team-scope:has(.nav-edition-tag) .nav-edition-tag {
  width: 20px;
  padding: 0;
  border: 0;
  margin-left: 0;
}
.workspace-nav:not(.is-collapsed) .group-toggle.is-team-scope:has(.nav-edition-tag) .group-chevron {
  grid-column: 4;
  width: 10px;
  height: 10px;
}
.group-count {
  padding: 0 6px;
  border-radius: 999px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-faint);
  font-size: 11px;
  font-family: var(--font-mono);
  line-height: 17px;
}
.group-toggle.is-active .group-count,
.group-toggle[aria-expanded='true'] .group-count {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
}
.nav-edition-tag {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  height: 18px;
  margin-left: auto;
  padding: 0 4px;
  border: 1px solid var(--accent-border);
  border-radius: 3px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: var(--fs-3xs);
  font-weight: 400;
  line-height: 16px;
  white-space: nowrap;
}
.nav-edition-tag + .nav-badge,
.nav-edition-tag + .nav-flyout-badge { margin-left: 0; }
.nav-flyout-title { display: flex; align-items: center; gap: 8px; }
.workspace-nav.is-collapsed .is-team-scope { position: relative; }
.workspace-nav.is-collapsed .nav-edition-tag {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 14px;
  height: 14px;
  padding: 0;
  font-size: 0;
  line-height: 12px;
}
.workspace-nav.is-collapsed .nav-edition-tag::after { content: '团'; font-size: 9px; }

.group-items { max-height: 0; overflow: hidden; transition: max-height 240ms var(--motion-settle, cubic-bezier(0.22, 1, 0.36, 1)); }
.workspace-nav section.is-plain .group-items { max-height: none; overflow: visible; }

/* 单独成组的入口（终端）跟在菜单后面，节奏要和普通菜单项一致：   原来又加 14px 上边距、又加 10px 内边距和一条分隔线，
   结果它和上面一项之间空出近两倍的距离，看着像掉队的一项。 */
.workspace-nav-bottom {
  margin-top: 2px;
}

/* 导航项未读角标 */
.nav-badge {
  margin-left: auto;
  min-width: 18px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--badge-bg);
  color: var(--badge-fg);
  font-size: var(--fs-3xs);
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  line-height: 18px;
  text-align: center;
}

/* 不归分类的入口（标题为空）：块内紧凑，块与块之间留一点呼吸 */
.workspace-nav section.is-plain + section.is-plain {
  margin-top: 0;
}

/* 分组标题做成和导航项同一节奏的一行：图标 + 名称 + 箭头 */
.workspace-nav h2,
.workspace-nav .subgroup-heading {
  margin: 0;
}

.workspace-nav section.nav-subgroup {
  margin: 0;
}

.group-items .subgroup-toggle {
  padding-left: 35px;
  box-shadow: none;
  background: var(--nav-item-bg);
}

.group-items > .nav-subgroup:first-child > .subgroup-heading > .subgroup-toggle {
  margin-top: 0;
}

.nav-subgroup:not(.is-plain) > .group-items > .workspace-nav-link {
  padding-left: 48px;
}

.group-toggle {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  height: 42px;
  margin: 7px 0;
  padding: 0 10px 0 20px;
  border: 0;
  border-radius: 4px;
  background: var(--nav-item-bg);
  box-shadow: var(--nav-item-shadow);
  color: var(--text);
  font: inherit;
  font-size: 14px;
  font-weight: 400;
  letter-spacing: 0;
  text-align: left;
  cursor: pointer;
  transition: color 0.15s ease;
}

.group-toggle:hover {
  background: var(--nav-item-bg);
  color: var(--accent);
}

/* 不归分类的置顶入口（总览） */
.workspace-nav-pinned {
  margin: 0 0 8px;
}

/* 当前页所在的分组：收起时靠这个颜色提示"你在里面" */
.group-toggle.is-active {
  color: var(--accent);
}

.group-toggle.is-active .group-title {
  font-weight: 600;
}

.group-toggle:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}

.group-title {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.group-chevron {
  flex: none;
  opacity: .7;
  transition: transform var(--dur-base) ease;
}

.group-chevron.open {
  transform: rotate(180deg);
}
.nav-flyout {
  position: fixed;
  z-index: 3000;
  width: 192px;
  max-height: calc(100vh - 20px);
  overflow-y: auto;
  padding: 4px;
  box-sizing: border-box;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: 8px;
  box-shadow: 0 8px 24px rgb(0 0 0 / 0.14);
}
.nav-flyout-title { padding: 6px 8px 4px; font-size: var(--fs-2xs); color: var(--text-faint); }
.nav-flyout-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  height: 34px;
  padding: 0 8px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: background-color 140ms ease, color 140ms ease, transform 160ms var(--motion-settle, ease);
}
.nav-flyout-item:hover,
.nav-flyout-item.active { background: var(--accent-soft); color: var(--accent); transform: translateX(2px); }
.nav-flyout-group-toggle {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  height: 34px;
  padding: 0 8px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: background-color 140ms ease, color 140ms ease;
}
.nav-flyout-group-toggle:hover,
.nav-flyout-group-toggle.is-active {
  background: var(--accent-soft);
  color: var(--accent);
}
.nav-flyout-group-label {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.nav-flyout-item.is-sub {
  padding-left: 24px;
}
.nav-flyout-badge {
  margin-left: auto;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 8px;
  background: var(--danger);
  color: #fff;
  font-size: 9.5px;
  line-height: 16px;
  text-align: center;
}
</style>
