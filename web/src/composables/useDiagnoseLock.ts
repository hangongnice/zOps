import { ref, computed } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { tryLock, unlock, type ResourceType } from '@/api/collaboration'

/**
 * 诊断台资源锁管理 Composable
 *
 * 用于在开始诊断时自动锁定资源，诊断结束后自动释放
 */
export function useDiagnoseLock() {
  const lockedResources = ref<Map<string, { type: ResourceType; id: number }>>(new Map())
  const locking = ref(false)

  /**
   * 生成资源的唯一键
   */
  function getResourceKey(type: ResourceType, id: number): string {
    return `${type}:${id}`
  }

  /**
   * 尝试锁定资源（用于开始诊断前）
   *
   * @returns true=成功锁定，false=被其他人占用
   */
  async function tryLockResource(
    type: ResourceType,
    id: number,
    action: string = '正在诊断'
  ): Promise<boolean> {
    locking.value = true
    try {
      const resp = await tryLock({ resourceType: type, resourceId: id, action })

      if (resp.code !== 0) {
        ElMessage.error(resp.message)
        return false
      }

      if (!resp.data.success) {
        const currentLock = resp.data.currentLock
        if (currentLock) {
          // 被其他人占用
          try {
            await ElMessageBox.confirm(
              `该资源正在被 ${currentLock.username} 使用（${currentLock.action}）\n\n` +
              `您可以选择：\n` +
              `- 点击"取消"，等待对方释放后再操作\n` +
              `- 点击"继续"，强行开始诊断（可能产生冲突）`,
              '资源被占用',
              {
                type: 'warning',
                confirmButtonText: '继续诊断',
                cancelButtonText: '取消',
                distinguishCancelAndClose: true,
              }
            )
            return true
          } catch (action: any) {
            // 用户取消
            return false
          }
        }
        return false
      }

      // 锁定成功
      const key = getResourceKey(type, id)
      lockedResources.value.set(key, { type, id })
      return true
    } catch (e: any) {
      ElMessage.error(e.message || '锁定失败')
      return false
    } finally {
      locking.value = false
    }
  }

  /**
   * 释放资源锁（用于诊断结束后）
   */
  async function unlockResource(type: ResourceType, id: number): Promise<void> {
    const key = getResourceKey(type, id)
    // 换目标和页面卸载可能同时清理同一把锁。
    if (!lockedResources.value.delete(key)) return

    try {
      await unlock({ resourceType: type, resourceId: id })
    } catch (e: any) {
      console.warn('释放资源锁失败:', e)
    }
  }

  /**
   * 释放所有锁定的资源
   */
  async function unlockAll(): Promise<void> {
    const tasks = Array.from(lockedResources.value.values()).map(({ type, id }) =>
      unlockResource(type, id)
    )
    await Promise.all(tasks)
  }

  /**
   * 判断资源是否已被当前会话锁定
   */
  function isLockedByMe(type: ResourceType, id: number): boolean {
    const key = getResourceKey(type, id)
    return lockedResources.value.has(key)
  }

  return {
    lockedResources: computed(() => lockedResources.value),
    locking: computed(() => locking.value),
    tryLockResource,
    unlockResource,
    unlockAll,
    isLockedByMe,
  }
}
