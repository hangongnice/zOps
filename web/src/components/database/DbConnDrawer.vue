<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  hostDbRemoteAccess,
  hostDbRootPassword,
  type DbEngine,
  type HostDbTarget,
} from '@/api/database'

const props = defineProps<{
  modelValue: boolean
  engine: DbEngine
  from: 'local' | 'remote'
  hostId: number | null
  hostAddress: string
  hostName: string
  containerName?: string
  port: number | null
  internalPort?: number | null
  dbUser?: string
  running: boolean
  remoteAccess: boolean
  target?: HostDbTarget | null
  canManage?: boolean
}>()

const allowPrivilegedOps = computed(() => props.canManage !== false)

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'updated'): void
  (e: 'bind-credentials'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v),
})

const remoteSwitch = ref(props.remoteAccess)
const newPassword = ref('')
const saving = ref(false)

watch(() => props.remoteAccess, (v) => { remoteSwitch.value = v })
watch(() => props.modelValue, (open) => {
  if (open) {
    remoteSwitch.value = props.remoteAccess
    newPassword.value = ''
  }
})

const containerHost = computed(() => props.containerName || props.target?.name || '127.0.0.1')
const containerPort = computed(() => props.internalPort || (props.engine === 'postgres' ? 5432 : props.engine === 'redis' ? 6379 : props.engine === 'mongodb' ? 27017 : 3306))
const externalHost = computed(() => props.hostAddress || props.hostName || '127.0.0.1')
const externalPort = computed(() => props.port ?? containerPort.value)

function connUrl(isContainer: boolean) {
  const h = isContainer ? containerHost.value : externalHost.value
  const p = isContainer ? containerPort.value : externalPort.value
  const u = props.dbUser || (props.engine === 'postgres' ? 'postgres' : 'root')
  if (props.engine === 'postgres') return `postgresql://${u}@${h}:${p}/postgres`
  if (props.engine === 'redis') return `redis://${h}:${p}`
  if (props.engine === 'mongodb') return `mongodb://${h}:${p}`
  return `mysql://${u}@${h}:${p}`
}

const cliCommand = computed(() => {
  const h = externalHost.value
  const p = externalPort.value
  const u = props.dbUser || (props.engine === 'postgres' ? 'postgres' : 'root')
  if (props.engine === 'postgres') return `psql -h ${h} -p ${p} -U ${u}`
  if (props.engine === 'redis') return `redis-cli -h ${h} -p ${p}`
  if (props.engine === 'mongodb') return `mongosh "mongodb://${h}:${p}"`
  return `mysql -h${h} -P${p} -u${u} -p`
})

async function copy(text: string, label = '已复制') {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(label)
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function genRandomPassword() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789!@#$%'
  let out = ''
  for (let i = 0; i < 16; i++) out += chars[Math.floor(Math.random() * chars.length)]
  newPassword.value = out
}

async function onToggleRemote(val: boolean | string | number) {
  if (!props.hostId || !props.target) return
  const enable = Boolean(val)
  try {
    await ElMessageBox.confirm(
      enable ? '开启 root 远程访问会允许外部主机直接连接 MySQL，请确保防火墙与强口令已配置。确认开启？' : '关闭后将移除 root@% 远程登录权限，仅保留本机访问。确认关闭？',
      '远程访问',
      { confirmButtonText: '确定', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    remoteSwitch.value = !enable
    return
  }
  saving.value = true
  try {
    const r = await hostDbRemoteAccess(props.hostId, props.target, enable, newPassword.value || undefined)
    if (r.code !== 0) {
      remoteSwitch.value = !enable
      ElMessage.error(r.message || '修改远程访问失败')
      return
    }
    ElMessage.success(enable ? '已开启 root 远程访问' : '已关闭 root 远程访问')
    emit('updated')
  } catch (e) {
    remoteSwitch.value = !enable
    ElMessage.error(toErrorText(e, '修改远程访问失败'))
  } finally {
    saving.value = false
  }
}

async function onSavePassword() {
  if (!props.hostId || !props.target) return
  if (newPassword.value.length < 6) {
    ElMessage.warning('新密码长度至少 6 位')
    return
  }
  try {
    await ElMessageBox.confirm('确认修改数据库 root 密码？依赖该密码的应用需同步更新连接配置。', '修改 root 密码', {
      confirmButtonText: '确认修改',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  saving.value = true
  try {
    const r = await hostDbRootPassword(props.hostId, props.target, newPassword.value)
    if (r.code !== 0) {
      ElMessage.error(r.message || '修改密码失败')
      return
    }
    ElMessage.success('root 密码已更新')
    newPassword.value = ''
    visible.value = false
    emit('updated')
  } catch (e) {
    ElMessage.error(toErrorText(e, '修改密码失败'))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="连接信息" width="min(560px, 94vw)" append-to-body align-center destroy-on-close>
    <div class="db-conn-body">
      <section v-if="from === 'local' && target?.source === 'docker'" class="db-conn-sec">
        <div class="db-conn-sec-head">
          <span>容器连接</span>
          <button type="button" class="link-btn" @click="copy(connUrl(true), '容器连接 URL 已复制')">复制连接 URL</button>
        </div>
        <div class="db-conn-card">
          <div class="db-conn-row">
            <span>地址</span>
            <strong class="mono">{{ containerHost }}</strong>
            <button type="button" class="link-btn" @click="copy(containerHost, '地址已复制')">复制</button>
          </div>
          <div class="db-conn-row">
            <span>端口</span>
            <strong class="mono">{{ containerPort }}</strong>
            <button type="button" class="link-btn" @click="copy(String(containerPort), '端口已复制')">复制</button>
          </div>
        </div>
        <p class="db-conn-help">PHP 运行环境 / 容器安装的应用使用此连接地址</p>
      </section>

      <section class="db-conn-sec">
        <div class="db-conn-sec-head">
          <span>外部连接</span>
          <button type="button" class="link-btn" @click="copy(connUrl(false), '外部连接 URL 已复制')">复制连接 URL</button>
        </div>
        <div class="db-conn-card">
          <div class="db-conn-row">
            <span>地址</span>
            <strong class="mono">{{ externalHost }}</strong>
            <button type="button" class="link-btn" @click="copy(externalHost, '地址已复制')">复制</button>
          </div>
          <div class="db-conn-row">
            <span>端口</span>
            <strong class="mono">{{ port ?? '未映射到宿主机' }}</strong>
            <button v-if="port" type="button" class="link-btn" @click="copy(String(port), '端口已复制')">复制</button>
          </div>
        </div>
        <p class="db-conn-help">非容器环境或外部连接需使用此地址。</p>
      </section>

      <section class="db-conn-sec">
        <div class="db-conn-sec-head">
          <span>命令行</span>
          <button type="button" class="link-btn" @click="copy(cliCommand, '命令已复制')">复制命令</button>
        </div>
        <code class="db-cli-box">{{ cliCommand }}</code>
      </section>

      <el-divider border-style="dashed" />

      <template v-if="from === 'local' && engine === 'mysql' && hostId && target && allowPrivilegedOps">
        <div class="db-conn-field">
          <label>远程访问</label>
          <el-switch v-model="remoteSwitch" :disabled="!running || saving" @change="onToggleRemote" />
          <p class="db-conn-help">root 账号远程连接 MySQL 有安全风险，开启需谨慎！</p>
        </div>

        <div class="db-conn-field">
          <label>重置 root 密码</label>
          <div class="db-pwd-row">
            <el-input v-model="newPassword" type="password" show-password clearable placeholder="输入新密码（至少 6 位）" />
            <el-button @click="copy(newPassword, '密码已复制')" :disabled="!newPassword">复制</el-button>
            <el-button @click="genRandomPassword">随机密码</el-button>
          </div>
          <p class="db-conn-help">出于安全策略，现有密码不回显；如需将独立凭据保存到平台实例，可点击下方按钮。</p>
        </div>
      </template>

      <div v-else-if="from === 'local' && engine === 'mysql' && hostId && target && !allowPrivilegedOps" class="db-conn-field">
        <label>管理员凭据治理</label>
        <p class="db-conn-help">当前主机为团队共享资产，重置数据库 root 密码与开启 root 远程访问仅限团队管理员操作。</p>
      </div>

      <div v-else class="db-conn-field">
        <label>账号与口令</label>
        <p class="db-conn-help">登录账号：<strong class="mono">{{ dbUser || 'default' }}</strong> · 口令已加密保存（出于安全不回显）</p>
      </div>
    </div>

    <template #footer>
      <div class="db-dlg-foot">
        <el-button v-if="from === 'local'" @click="emit('bind-credentials')">登记 / 编辑凭据</el-button>
        <div class="db-dlg-foot-right">
          <el-button @click="visible = false">取消</el-button>
          <el-button
            v-if="from === 'local' && engine === 'mysql' && hostId && target && allowPrivilegedOps"
            type="primary"
            :loading="saving"
            :disabled="!running || !newPassword"
            @click="onSavePassword"
          >确认</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.db-conn-body { display: flex; flex-direction: column; gap: 16px; }
.db-conn-sec { display: flex; flex-direction: column; gap: 6px; }
.db-conn-sec-head { display: flex; align-items: center; justify-content: space-between; font-size: 13.5px; font-weight: 500; color: var(--text); }
.db-conn-card {
  padding: 10px 14px;
  border: 1px solid var(--card-border);
  border-radius: 6px;
  background: var(--bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.db-conn-row { display: flex; align-items: center; gap: 12px; font-size: 13.5px; }
.db-conn-row > span { width: 42px; color: var(--text-muted); flex: none; }
.db-conn-row > strong { flex: 1; color: var(--text); font-weight: 500; overflow-wrap: anywhere; }
.db-conn-help { margin: 0; font-size: 12px; color: var(--text-faint); line-height: 1.5; }
.db-cli-box {
  display: block;
  padding: 8px 12px;
  border-radius: 6px;
  background: var(--bg-subtle);
  border: 1px solid var(--card-border);
  font-family: var(--font-mono, ui-monospace, Consolas, monospace);
  font-size: 12.5px;
  color: var(--text);
  overflow-wrap: anywhere;
}
.db-conn-field { display: flex; flex-direction: column; gap: 8px; }
.db-conn-field > label { font-size: 13.5px; font-weight: 500; color: var(--text); }
.db-pwd-row { display: flex; align-items: center; gap: 6px; }
.db-dlg-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.db-dlg-foot-right { display: flex; gap: 8px; margin-left: auto; }
.mono { font-family: var(--font-mono, ui-monospace, Consolas, monospace); }
</style>
