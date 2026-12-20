<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { toErrorText } from '@/api/http'
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { useAuthStore } from '@/stores/auth'
import AnnounceDialog from '@/components/AnnounceDialog.vue'
import NotificationInbox from '@/components/NotificationInbox.vue'
import { useEdition } from '@/composables/useEdition'
import {
  broadcastNotice,
  listNotices,
  markAllNoticesRead,
  markNoticeRead,
  revokeAnnouncement,
  type AppNotice,
} from '@/api/notice'
const { personal } = useEdition()

const auth = useAuthStore()
const isAdmin = computed(() => auth.admin)
const router = useRouter()

const notices = ref<AppNotice[]>([])
const loading = ref(false)
const loadingMore = ref(false)
const publishing = ref(false)
const markingAll = ref(false)
const markingIds = ref(new Set<EntityId>())
const unread = ref(0)
const hasMore = ref(false)
const nextBeforeId = ref<EntityId | null>(null)
const throughId = ref<EntityId | null>(null)
/** 加载失败与「没有数据」是两回事：后端没起时不能显示成「暂无公告」。 */
const loadError = ref('')

const showAnnounce = ref(false)

function publishNotice() {
  showAnnounce.value = true
}

async function submitAnnounce(payload: { title: string; content: string }) {
  if (publishing.value) return
  publishing.value = true
  try {
    const r = await broadcastNotice(payload.title, payload.content)
    if (r.code !== 0) {
      ElMessage.error(r.message || '发布失败')
      return
    }
    showAnnounce.value = false
    ElMessage.success(`公告已发送给 ${r.data.sent} 个账号`)
    await load()
  } catch {
    ElMessage.error('发布结果未知，请先刷新消息核对后再重试')
  } finally {
    publishing.value = false
  }
}

/** 管理员删除公告。 */
const revoking = ref(new Set<EntityId>())
async function revoke(n: AppNotice) {
  if (!n.canRevoke || revoking.value.has(n.id)) return
  revoking.value.add(n.id)
  try {
    await ElMessageBox.confirm(
      `删除公告「${n.title}」？删除后所有用户将无法查看该公告。`,
      '删除公告',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
    const r = await revokeAnnouncement(n.id)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success(`已删除 ${r.data.deleted} 条`)
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e, '删除失败，请稍后再试'))
  } finally { revoking.value.delete(n.id) }
}

async function load() {
  loading.value = true
  try {
    const r = await listNotices()
    if (r.code === 0) {
      notices.value = r.data.items
      hasMore.value = r.data.hasMore
      nextBeforeId.value = r.data.nextBeforeId
      throughId.value = r.data.items[0]?.id ?? null
      unread.value = r.data.unreadCount
      loadError.value = ''
    } else {
      loadError.value = r.message || '消息加载失败，请重试'
    }
  } catch (e) {
    loadError.value = '公告加载失败，请稍后重试；如持续失败，请联系管理员'
    ElMessage.error(loadError.value)
  } finally {
    loading.value = false
  }
}

async function loadMore() {
  if (loadingMore.value || nextBeforeId.value === null) return
  loadingMore.value = true
  try {
    const r = await listNotices(nextBeforeId.value)
    if (r.code !== 0) throw new Error(r.message || '加载失败')
    const existing = new Set(notices.value.map(n => n.id))
    notices.value.push(...r.data.items.filter(n => !existing.has(n.id)))
    hasMore.value = r.data.hasMore
    nextBeforeId.value = r.data.nextBeforeId
  } catch (e) {
    ElMessage.error(toErrorText(e, '加载更多失败，请重试'))
  } finally { loadingMore.value = false }
}

async function markOne(n: AppNotice) {
  if (n.read || markingIds.value.has(n.id)) return
  markingIds.value.add(n.id)
  try {
    const r = await markNoticeRead(n.id)
    if (r.code !== 0) throw new Error(r.message || '标记失败')
    n.read = true
    unread.value = Math.max(0, unread.value - 1)
    window.dispatchEvent(new Event('notices-updated'))
  } catch (e) {
    ElMessage.error(toErrorText(e, '标记已读失败，请重试'))
  } finally { markingIds.value.delete(n.id) }
}

/**
 * 管理员收到的 DEPLOY_GRANT 只有「新的部署权限申请」——
 * 批准/拒绝/收回的结果通知只发给申请人。所以管理员点这类消息
 * 可以直接去审批页，不用自己再从侧栏找。
 *
 * 普通用户的「部署权限已批准」带他们进新对话，接着就能切部署模式；
 * 被拒绝/被收回不跳，留在消息里看原因。旧消息与结果通知共用同一个
 * type，只能按后端固定标题区分。
 */
function noticeKind(n: AppNotice): 'review' | 'chat' | null {
  if (n.type !== 'DEPLOY_GRANT') return null
  if (isAdmin.value && !personal.value) return 'review'
  return n.title === '部署权限已批准' ? 'chat' : null
}

function openNotice(n: AppNotice) {
  void markOne(n)
  const kind = noticeKind(n)
  if (kind === 'review') router.push({ name: 'approvals' })
  if (kind === 'chat') router.push({ name: 'diagnose', query: { new: String(Date.now()) } })
}

async function readAll() {
  if (markingAll.value || throughId.value === null) return
  try {
    await ElMessageBox.confirm(`将截至当前列表的 ${unread.value} 条未读消息全部标为已读？`, '全部标为已读', {
      confirmButtonText: '全部标为已读', cancelButtonText: '取消', type: 'warning',
    })
  } catch { return }
  markingAll.value = true
  try {
    const r = await markAllNoticesRead(throughId.value)
    if (r.code !== 0) throw new Error(r.message || '标记失败')
    window.dispatchEvent(new Event('notices-updated'))
    ElMessage.success(`已标记 ${r.data.count} 条消息`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '标记已读失败，请重试'))
  } finally { markingAll.value = false }
}

onMounted(load)
</script>

<template>
  <NotificationInbox title="消息中心" :items="notices" :unread="unread" :loading="loading" :error="loadError" :more="hasMore" encoded-text
    :team-filters="!personal" :security-link="isAdmin && !personal" @retry="load" @open="markOne">
    <template #tools>
      <button v-if="isAdmin" type="button" class="sk-btn sk-btn-primary" @click="publishNotice">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 11l18-5v12L3 14v-3z" /><path d="M11.6 16.8a3 3 0 1 1-5.8-1.6" /></svg>
        发布公告
      </button>
      <button type="button" class="sk-btn sk-btn-ghost" :disabled="unread === 0" :aria-busy="markingAll" @click="readAll">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 6 7 17l-5-5" /><path d="m22 10-7.5 7.5L13 16" /></svg>
        全部标为已读
      </button>
      <button type="button" class="sk-btn sk-btn-ghost" :disabled="loading || loadingMore" @click="load">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 12a9 9 0 1 1-2.64-6.36" /><path d="M21 3v6h-6" /></svg>
        刷新
      </button>
    </template>
    <template #more>
      <button v-if="hasMore" type="button" class="sk-btn sk-btn-ghost notice-more" :disabled="loadingMore || loading" @click="loadMore">加载更多</button>
    </template>
    <template #actions="{ item }">
      <button v-if="noticeKind(item)" type="button" class="sk-btn sk-btn-primary" @click="openNotice(item)">{{ noticeKind(item) === 'review' ? '去审批' : '去对话' }}</button>
    </template>
    <template #quick-actions="{ item }">
      <button v-if="!item.read" type="button" class="sk-btn sk-btn-ghost" :disabled="markingIds.has(item.id)" @click="markOne(item)">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 6 9 17l-5-5" /></svg>
        标为已读
      </button>
      <button v-if="isAdmin && item.type === 'ANNOUNCEMENT'" type="button" class="sk-btn sk-btn-danger" :disabled="!item.canRevoke || revoking.has(item.id)"
        :title="item.canRevoke ? '删除公告' : '历史公告缺少批次标识，无法安全撤回'" @click="revoke(item)">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 6h18" /><path d="M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2" /><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" /></svg>
        撤回公告
      </button>
    </template>
  </NotificationInbox>
  <AnnounceDialog :open="showAnnounce" :busy="publishing" @close="showAnnounce = false" @submit="submitAnnounce" />
</template>

<style scoped>
.notice-more { display: block; margin: 12px auto; }
</style>
