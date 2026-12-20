<script setup lang="ts">
import '@/styles/pages/catalog.css'
import '@/styles/pages/expert.css'
import { toErrorText } from '@/api/http'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { listPanelRoles, type PanelRole } from '@/api/panel'
import ExpertIcon from '@/components/ExpertIcon.vue'
import ExpertBadge from '@/components/ExpertBadge.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import RIcon from '@/ridge/RIcon.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import {
  availableExpertTeams,
  EXPERT_CATEGORIES, expertCategory, expertTags, isPrimaryExpert, orderedExperts, type ExpertTeam,
} from '@/config/expertCatalog'

const router = useRouter()
const tab = ref<'experts' | 'teams'>('experts')

/** 页签组件只发字符串，收窄回两个取值。 */
function onTabChange(v: string) {
  tab.value = v as 'experts' | 'teams'
}
const roles = ref<PanelRole[]>([])
const selectedKey = ref('')
const keyword = ref('')
const filtersOpen = ref(false)
const catalogHeading = ref<HTMLElement | null>(null)
const showExtended = ref(false)
const sort = ref<'recommended' | 'name'>('recommended')
const loading = ref(false)
const loadError = ref('')
const category = ref('ALL')
const taskMode = ref('ALL')
const page = ref(0)
const pageSize = ref(8)
const resultsPane = ref<HTMLElement>()
let sizeObserver: ResizeObserver | undefined
let pageFrame: number | undefined

function syncPageSize() {
  pageFrame = undefined
  if (!resultsPane.value) return
  const next = Number(getComputedStyle(resultsPane.value).getPropertyValue('--experts-per-page')) || 8
  if (next === pageSize.value) return
  // 切换列数时保留本页第一位专家所在的位置。
  page.value = Math.floor(page.value * pageSize.value / next)
  pageSize.value = next
}

onMounted(() => {
  if (!window.ResizeObserver || !resultsPane.value) return
  sizeObserver = new ResizeObserver(() => {
    // 调整卡片数量会改变被观察区域的高度，在下一帧按最新断点更新分页。
    if (pageFrame === undefined) pageFrame = requestAnimationFrame(syncPageSize)
  })
  sizeObserver.observe(resultsPane.value)
})
onBeforeUnmount(() => {
  sizeObserver?.disconnect()
  if (pageFrame !== undefined) cancelAnimationFrame(pageFrame)
})

const fieldIcons = {
  ALL: 'layout-grid', infrastructure: 'server', network: 'network', application: 'database',
  engineering: 'code-xml', delivery: 'boxes', kubernetes: 'hexagon', security: 'shield-check',
}
const primaryRoles = computed(() => orderedExperts(roles.value))
const extendedCount = computed(() => roles.value.length - primaryRoles.value.length)
const visibleRoles = computed(() => orderedExperts(roles.value, showExtended.value))
const allTeams = computed(() => availableExpertTeams(roles.value))
const active = computed(() => roles.value.find((r) => r.key === selectedKey.value) || null)
const matches = (...values: string[]) => values.join(' ').toLowerCase().includes(keyword.value.trim().toLowerCase())

function isTeam(item: PanelRole | ExpertTeam): item is ExpertTeam { return 'members' in item }
function modeLabel(item: PanelRole | ExpertTeam) {
  if (item.taskMode !== 'DEPLOY') return '只读排查'
  return !isTeam(item) && item.canLead === false ? '只读评审' : '授权部署'
}
const matching = computed(() => {
  const items: (PanelRole | ExpertTeam)[] = tab.value === 'teams' ? allTeams.value : orderedExperts(roles.value,true)
  return items.flatMap(item => {
    const team = isTeam(item)
    const tags = team ? item.tags : expertTags(item)
    const field = team ? item.category : expertCategory(item.key)
    const members = team ? item.members.map(m => m.name) : []
    if (taskMode.value !== 'ALL' && item.taskMode !== taskMode.value) return []
    if (!matches(item.name, item.description, item.key, ...tags, ...members)) return []
    return [{item, tags, field}]
  })
})
const candidates = computed(() => showExtended.value || tab.value === 'teams'
  ? matching.value : matching.value.filter(e => isPrimaryExpert(e.item.key)))
const extraMatches = computed(() => tab.value === 'experts' && !showExtended.value
  ? matching.value.filter(e => !isPrimaryExpert(e.item.key) && (category.value === 'ALL' || category.value === e.field)).length : 0)
const categories = computed(() => EXPERT_CATEGORIES.map(field => ({
  ...field, count:field.value === 'ALL' ? candidates.value.length : candidates.value.filter(e => e.field === field.value).length,
})))
const results = computed(() => {
  const filtered = candidates.value.filter(e => category.value === 'ALL' || e.field === category.value)
  return sort.value === 'name' ? filtered.sort((a,b) => a.item.name.localeCompare(b.item.name,'zh-CN')) : filtered
})
const hasFilters = computed(() => !!keyword.value.trim() || taskMode.value !== 'ALL' || category.value !== 'ALL')
function clearFilters() {
  keyword.value = ''
  taskMode.value = category.value = 'ALL'
}
const promptSections = computed(() => {
  const marks = new Set(['你是谁', '你负责什么', '你怎么判断', '你不负责什么', '你怎么输出'])
  const sections: { title: string; body: string }[] = []
  let current = { title: '', body: '' }
  for (const line of (active.value?.prompt || '').split('\n')) {
    if (marks.has(line.trim())) {
      if (current.body.trim()) sections.push(current)
      current = { title: line.trim(), body: '' }
    } else current.body += line + '\n'
  }
  if (current.body.trim()) sections.push(current)
  return sections
})

const paged = computed(() => results.value.slice(page.value * pageSize.value, (page.value + 1) * pageSize.value))
async function changePage(index:number) {
  page.value = index
  await nextTick()
  catalogHeading.value?.focus({preventScroll:true})
  catalogHeading.value?.scrollIntoView({block:'nearest'})
}
watch([category, taskMode, keyword, sort, showExtended, tab], () => { page.value = 0 })

function inspect(role: PanelRole) {
  selectedKey.value = role.key
}
function detailVisibility(value: boolean) { if (!value) selectedKey.value = '' }
async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const result = await listPanelRoles()
    if (result.code !== 0) throw new Error(result.message || '专家列表加载失败')
    roles.value = result.data || []
    page.value = Math.min(page.value, Math.max(0,Math.ceil(results.value.length / pageSize.value)-1))
  } catch (e) {
    loadError.value = toErrorText(e, '专家列表加载失败，请稍后重试')
    ElMessage.error(loadError.value)
  } finally { loading.value = false }
}
function summon(role: PanelRole) {
  router.push({ name: 'diagnose', query: {
    new: String(Date.now()), panel: '1', expert: role.name, expertKey: role.key, mode: role.taskMode,
  } })
}
function summonTeam(team: ExpertTeam) {
  router.push({ name: 'diagnose', query: {
    new: String(Date.now()), panel: '1', team: team.key, expert: team.name,
    expertKeys: team.members.map((m) => m.key).join(','), mode: team.taskMode,
  } })
}
onMounted(load)
watch(tab, () => { selectedKey.value = '' })
</script>


<template>
  <div class="sk-page expert-directory">
    <ResourceHeading title="专家团">
      <template #meta>选择一位专家，或让多位专家协作。排查只读，部署需授权。</template>
      <template #tabs>
        <ModuleTabs :model-value="tab" :tabs="[
          {key:'experts',label:'专家',count:visibleRoles.length},
          {key:'teams',label:'专家团',count:allTeams.length},
        ]" aria-label="专家与专家团" @update:model-value="onTabChange" />
      </template>
    </ResourceHeading>

    <div class="directory-layout">
      <aside class="directory-filters surface" aria-label="目录筛选">
        <div class="rail-heading"><h2>专业领域</h2><button type="button" class="filter-toggle" :aria-expanded="filtersOpen"
          aria-controls="expert-filter-fields" @click="filtersOpen=!filtersOpen">筛选</button></div>
        <div id="expert-filter-fields" class="filter-fields" :class="{expanded:filtersOpen}">
          <nav aria-label="专家领域">
            <button v-for="field in categories" :key="field.value" type="button" :aria-pressed="category===field.value" @click="category=field.value">
              <RIcon :name="fieldIcons[field.value]" :size="16" />
              <span>{{ field.label }}</span><small v-if="!loading && !loadError">{{ field.count }}</small>
            </button>
          </nav>
          <label class="task-type"><span>任务类型</span>
            <select v-model="taskMode" aria-label="任务类型">
              <option value="ALL">全部任务</option><option value="DIAGNOSE">只读排查</option><option value="DEPLOY">授权部署</option>
            </select>
          </label>
          <label v-if="tab==='experts' && extendedCount" class="ex-extended"><input v-model="showExtended" type="checkbox" /><span>显示扩展方向 <small>{{ extendedCount }}</small></span></label>
        </div>
      </aside>

      <section ref="resultsPane" class="directory-results" aria-labelledby="expert-directory-title">
        <header class="catalog-head">
          <div class="catalog-title"><h2 id="expert-directory-title" ref="catalogHeading" tabindex="-1">{{ category==='ALL'
            ? tab==='experts' ? '专家目录' : '专家团目录' : categories.find(f=>f.value===category)?.label }}</h2>
            <span v-if="!loading && !loadError">{{ results.length }} {{ tab==='teams' ? '组' : '位专家' }}</span></div>
          <div class="catalog-search">
            <label class="expert-search">
              <RIcon name="search" :size="16" />
              <input v-model="keyword" type="search" aria-label="搜索专家、技能或任务" placeholder="搜索专家、技能或任务" />
            </label>
            <select v-model="sort" aria-label="排序方式"><option value="recommended">推荐顺序</option><option value="name">名称顺序</option></select>
            <button v-if="hasFilters" type="button" class="ex-detail-link" @click="clearFilters">重置筛选</button>
          </div>
        </header>

        <div v-if="loading" class="empty-state surface" role="status">正在读取专家目录…</div>
        <div v-else-if="loadError" class="empty-state surface" role="alert">{{ loadError }} <button class="sk-btn" @click="load">重试</button></div>
        <div v-else-if="paged.length" class="roster" :class="{ 'k8s-roster': category === 'kubernetes' && tab === 'experts' }">
          <article v-for="{item, tags} in paged" :key="item.key" class="ex-card surface" :class="{'ex-team-card':isTeam(item)}">
            <header class="profile-head">
              <ExpertBadge :name="isTeam(item) ? item.icon : item.key" :color="item.color" :size="44" :team="isTeam(item)" />
              <div class="profile-title"><h3 class="ex-name">{{ item.name }}</h3>
                <span class="ex-card-mode" :class="{deploy:modeLabel(item)==='授权部署'}">
                  <RIcon :name="modeLabel(item)==='授权部署' ? 'lock-keyhole' : 'shield-check'" :size="13" />
                  {{ modeLabel(item) }}
                </span>
              </div>
            </header>
            <p class="ex-desc">{{ item.description }}</p>
            <ul class="tags" aria-label="擅长方向"><li v-for="tag in tags" :key="tag" class="ex-tag">{{ tag }}</li></ul>
            <div v-if="isTeam(item)" class="team-roster"><h4>参与成员 <span>{{ item.members.length }}</span></h4>
              <ul class="members"><li v-for="m in item.members" :key="m.key">
                <button type="button" class="ex-member" :aria-label="`查看${m.name}的职责`" @click="inspect(m)">
                  <ExpertIcon :name="m.key" :color="m.color" :size="16" />{{ m.name }}
                </button>
              </li></ul>
            </div>
            <footer class="card-foot">
              <button v-if="!isTeam(item)" type="button" class="ex-detail-link" @click="inspect(item)">查看职责</button>
              <button v-if="isTeam(item)" type="button" class="ex-cta" @click="summonTeam(item)">启用专家团<RIcon name="arrow-right" :size="15" /></button>
              <button v-else type="button" class="ex-cta" @click="summon(item)">选择专家<RIcon name="arrow-right" :size="15" /></button>
            </footer>
          </article>
        </div>
        <div v-else class="empty-state surface" role="status">
          <strong>{{ hasFilters ? '无符合条件的' : '暂无可用的' }}{{ tab==='teams' ? '专家团' : '专家' }}</strong>
          <button v-if="extraMatches" type="button" class="sk-btn sk-btn-primary" @click="showExtended = true">查看扩展方向的 {{ extraMatches }} 位专家</button>
          <button v-if="hasFilters" type="button" class="sk-btn" @click="clearFilters">清除筛选</button>
        </div>
        <div v-if="!loading && !loadError && results.length > pageSize" class="catalog-pager">
          <PanelPager :page="page" :page-size="pageSize" :total="results.length" @update:page="changePage" />
        </div>
      </section>
    </div>

    <el-dialog class="expert-profile-dialog" :model-value="!!active" :title="active?.name" width="min(640px,94vw)" @update:model-value="detailVisibility" align-center append-to-body>
      <section v-if="active" class="expert-brief">
        <header><ExpertBadge :name="active.key" :color="active.color" :size="44" /><div><b>{{ modeLabel(active) }}</b>
          <p>{{ active.description }}</p></div></header>
        <details v-if="active.prompt?.trim()" open><summary>职责与分析方法</summary>
          <div v-for="(section,i) in promptSections" :key="i" class="brief-section"><h3 v-if="section.title">{{ section.title }}</h3><p>{{ section.body.trim() }}</p></div>
        </details>
      </section>
      <template #footer><button v-if="active" class="sk-btn sk-btn-primary" @click="summon(active)">选择专家</button></template>
    </el-dialog>
  </div>
</template>
<style scoped>
.expert-directory,.expert-brief {
  font-family:var(--font-sans);
  font-size:var(--fs-base); line-height:1.6; color:var(--text);
}
.expert-directory { container:expert / inline-size; min-width:0; display:grid; align-content:start; grid-auto-rows:max-content; gap:12px; overflow-y:auto; }
.surface { background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-md); box-shadow:var(--shadow-card); min-width:0; }
.directory-layout { display:grid; grid-template-columns:184px minmax(0,1fr); gap:12px; align-items:start; }
.directory-filters { position:sticky; top:0; padding:14px 12px; }
.rail-heading { display:flex; justify-content:space-between; align-items:center; gap:8px; padding:0 8px 10px; }
.rail-heading h2,.team-roster h4 { margin:0; font-size:var(--fs-sm); font-weight:600; color:var(--text); }
.filter-fields nav { display:grid; gap:3px; }
.filter-fields nav button { display:flex; justify-content:space-between; align-items:center; gap:8px; width:100%; background:transparent; border:0; border-radius:var(--r-sm); padding:8px 10px; color:var(--text-muted); cursor:pointer; font:inherit; font-size:var(--fs-sm); text-align:start; transition:background var(--dur-fast), color var(--dur-fast); }
.filter-fields nav button:hover,.filter-toggle:hover { background:var(--bg-subtle); color:var(--text); }
.filter-fields nav button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); font-weight:600; box-shadow:inset 3px 0 var(--accent); }
.filter-fields small,.catalog-title span { font-variant-numeric:tabular-nums; font-size:var(--fs-xs); }
.task-type { display:grid; gap:6px; margin-top:14px; padding:14px 6px 0; border-top:1px solid var(--border); font-size:var(--fs-xs); color:var(--text-muted); }
.task-type select { width:100%; }
.ex-extended { display:flex; align-items:center; gap:6px; padding:12px 6px 0; font-size:var(--fs-xs); color:var(--text-muted); cursor:pointer; }
.ex-extended input { flex:none; accent-color:var(--accent); margin:0; }
.ex-extended small { color:var(--text-faint); font-variant-numeric:tabular-nums; }
select,.filter-toggle { font:inherit; font-size:var(--fs-xs); padding:0 28px 0 10px; height:32px; max-width:100%; border:1px solid var(--border-strong); border-radius:var(--r-sm); color:var(--text); background:var(--bg-input); box-sizing:border-box; }
.filter-toggle { display:none; padding:0 10px; cursor:pointer; }
.directory-results { min-width:0; display:grid; gap:12px; align-content:start; }
.catalog-head,.catalog-title,.catalog-search,.profile-head,.card-foot,.expert-brief header { display:flex; align-items:center; gap:10px; }
.catalog-head { justify-content:space-between; flex-wrap:wrap; padding:10px 16px; }
.catalog-title,.catalog-search { min-width:0; flex-wrap:wrap; }
.catalog-title h2 { font-size:var(--fs-lg); line-height:1.35; margin:0; font-weight:600; }
.catalog-title span,.team-roster h4 span { color:var(--text-muted); }
.catalog-search :deep(.p-search) { width:clamp(180px,18vw,260px); max-width:100%; }
.catalog-search :deep(input) { font-family:inherit; font-size:var(--fs-xs); }
.roster { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:12px; }
.ex-card { display:flex; flex-direction:column; gap:10px; padding:16px; transition:border-color var(--dur-fast), box-shadow var(--dur-fast); }
.ex-card:focus-within,.ex-card:hover { border-color:var(--accent-border); box-shadow:var(--shadow-lift); }
.profile-head { align-items:flex-start; gap:10px; }
.profile-title { flex:1; min-width:0; display:flex; flex-direction:column; align-items:flex-start; gap:4px; }
.ex-name { font-size:var(--fs-base); font-weight:600; line-height:1.4; text-wrap:balance; margin:0; overflow-wrap:anywhere; color:var(--text); }
.ex-card-mode { display:inline-flex; align-items:center; padding:1px 7px; border-radius:var(--r-sm); border:1px solid var(--success-border); background:var(--success-soft); color:var(--success-text,var(--success)); font-size:var(--fs-2xs); line-height:1.5; }
.ex-card-mode.deploy { border-color:var(--warn-border); background:var(--warn-soft); color:var(--warn-text,var(--warn)); }
.ex-desc { margin:0; color:var(--text-muted); font-size:var(--fs-xs); line-height:1.65; overflow-wrap:anywhere; min-height:3.3em; }
.tags,.members { display:flex; flex-wrap:wrap; gap:5px 6px; list-style:none; padding:0; margin:0; }
.ex-tag { font-size:var(--fs-2xs); color:var(--text-muted); background:var(--bg-subtle); padding:1px 7px; border:1px solid var(--border); border-radius:var(--r-sm); overflow-wrap:anywhere; }
.team-roster { padding-top:6px; border-top:1px dashed var(--border); }
.team-roster h4 { margin:0 0 6px; font-size:var(--fs-2xs); color:var(--text-muted); }
.ex-member { display:inline-flex; gap:5px; align-items:center; font:inherit; color:var(--accent); border:1px solid var(--border); border-radius:var(--r-sm); background:var(--bg-card); cursor:pointer; }
.ex-member { padding:3px 7px; font-size:var(--fs-xs); overflow-wrap:anywhere; }
.ex-member:hover { border-color:var(--accent); }
.ex-member:focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
.card-foot { flex-wrap:wrap; justify-content:space-between; margin-top:auto; padding-top:10px; border-top:1px solid var(--border); }
.ex-detail-link,.ex-cta { min-height:30px; cursor:pointer; font:inherit; font-size:var(--fs-xs); border-radius:var(--r-sm); }
.ex-detail-link { background:transparent; color:var(--text-muted); border:0; padding:2px 0; }
.ex-detail-link:hover { color:var(--accent); text-decoration:underline; }
.ex-cta { color:var(--accent); background:var(--bg-card); border:1px solid var(--accent-border); padding:4px 12px; margin-inline-start:auto; font-weight:500; transition:background var(--dur-fast), border-color var(--dur-fast); }
.ex-cta:hover { background:var(--accent-soft); border-color:var(--accent); }
.catalog-pager { padding:10px 16px; }
.catalog-pager :deep(.p-pager) { padding:0; border-top:0; font-size:var(--fs-xs); }
.empty-state { padding:36px 24px; display:grid; justify-items:center; text-align:center; gap:12px; }
.expert-brief { display:grid; gap:14px; }.expert-brief header { align-items:flex-start; }.expert-brief b,.brief-section h3 { font-weight:600; }
.expert-brief p { margin:4px 0; overflow-wrap:anywhere; }.expert-brief details { border-top:1px solid var(--border); padding:10px 0 0; }
.expert-brief summary { cursor:pointer; color:var(--accent); }.brief-section { margin-top:10px; white-space:pre-wrap; }.brief-section h3 { font-size:var(--fs-base); margin:0; }
:global(.expert-profile-dialog .el-dialog__title) { font-size:var(--fs-xl); line-height:1.45; }
@container expert (max-width:1280px) { .roster { grid-template-columns:repeat(3,minmax(0,1fr)); } }
@container expert (max-width:940px) { .roster { grid-template-columns:repeat(2,minmax(0,1fr)); } }
.roster.k8s-roster { grid-template-columns:repeat(auto-fit,minmax(min(245px,100%),1fr)); }
@container expert (max-width:740px) {
  .directory-layout { grid-template-columns:minmax(0,1fr); gap:10px; }.directory-filters { position:static; padding:10px 12px; }.rail-heading { padding:0; }.filter-toggle { display:inline-block; }
  .filter-fields:not(.expanded) { display:none; }.filter-fields nav { margin-top:8px; grid-template-columns:repeat(auto-fit,minmax(min(130px,100%),1fr)); }
  .catalog-head { padding:12px; }.catalog-search { width:100%; }.catalog-search :deep(.p-search) { width:auto; flex:1 1 150px; }
}
@container expert (max-width:580px) { .roster { grid-template-columns:minmax(0,1fr); }.ex-card { padding:14px; } }
@media (pointer:coarse) { .ex-cta,.ex-detail-link,.filter-toggle { min-height:44px; } }
</style>
