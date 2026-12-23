<script setup lang="ts">
/**
 * 首次连接前确认主机指纹。
 *
 * <p>为什么需要这一步：平台在拿到并确认指纹之前不会发送 SSH 密码
 * （否则中间人可以冒充主机拿到密码）。但用户没法凭空知道指纹，
 * 所以这里先把「对面报上来的公钥」显示出来，让用户从可信渠道核对，
 * 再点「确认并保存」。
 *
 * <p>「可信渠道」不是客套话：云控制台的密钥页、服务器本机的
 * {@code ssh-keygen -lf /etc/ssh/ssh_host_*_key.pub}、或者装机时记下的值。
 * 直接从对话框里抄下来的值不构成核对 —— 那等于谁连上都信。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { collectHostMetrics } from '@/api/metric'
import { testHost, probeHostFingerprint, saveHostFingerprint, type FingerprintProbe, type Host } from '@/api/host'

const props = defineProps<{
  open: boolean
  host: Host | null
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'saved'): void
}>()

const probing = ref(false)
const saving = ref(false)
const result = ref<FingerprintProbe | null>(null)
const error = ref('')
/** 用户勾选「我已经从可信渠道核对过」才能保存 */
const confirmed = ref(false)

const hostLabel = computed(() => {
  const h = props.host
  if (!h) return ''
  return `${h.name}（${h.host}:${h.port}）`
})

let revision = 0
async function probe() {
  const current = ++revision
  if (!props.host) return
  probing.value = true
  error.value = ''
  result.value = null
  confirmed.value = false
  try {
    const r = await probeHostFingerprint(props.host.id)
    if (current !== revision) return
    if (r.code !== 0) {
      error.value = r.message || '读取主机指纹失败'
      return
    }
    if (!r.data.ok) {
      error.value = r.data.errorMessage || '未能获取主机指纹'
      return
    }
    result.value = r.data
  } catch (e) {
    if (current === revision) error.value = toErrorText(e, '读取主机指纹失败')
  } finally {
    if (current === revision) probing.value = false
  }
}

async function save() {
  if (!props.host || !result.value || !confirmed.value || saving.value || probing.value) return
  const id = props.host.id
  const current = revision
  saving.value = true
  try {
    const r = await saveHostFingerprint(id, {
      expectedHost: props.host.host, expectedPort: props.host.port,
      hostKeyFp: result.value.hostKeyFp,
      observedFp: result.value.hostKeyFp,
      hostKeyType: result.value.hostKeyType,
    })
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存失败')
      return
    }
    if (current !== revision) return
    ElMessage.success('指纹已保存，正在测试连接')
    try {
      const test = await testHost(id)
      if (test.code !== 0 || !test.data?.connected) {
        ElMessage.warning(test.data?.errorMessage || test.message || 'SSH 连接失败')
      } else {
        const sample = await collectHostMetrics(id)
        if (sample.code === 0 && sample.data) ElMessage.success('连接成功，已完成首次采集')
        else ElMessage.warning(sample.message || '连接成功，暂未采集到数据')
      }
    } catch (e) {
      ElMessage.warning(toErrorText(e, '指纹已保存，连接测试或采集失败'))
    }
    if (current !== revision) return
    emit('update:open', false)
    emit('saved')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

// 每次打开都重新探测：指纹可能在这期间变了（重装系统），旧值不能直接复用
watch(() => [props.open, props.host?.id, props.host?.host, props.host?.port], () => {
  ++revision
  if (props.open) void probe()
}, { immediate: true })

function close() {
  emit('update:open', false)
}
</script>

<template>
  <el-dialog
    :model-value="open"
    :close-on-click-modal="!saving" :close-on-press-escape="!saving" :show-close="!saving"
    title="确认主机指纹"
    width="min(620px, 94vw)"
    @update:model-value="(v: boolean) => emit('update:open', v)"
   align-center append-to-body>
    <div class="fp-body">
      <p class="fp-lead">
        平台在确认主机指纹之前不会发送 SSH 密码 —— 以防中间人攻击导致凭据泄露。
        下面是对面报上来的公钥指纹，请先核对，再确认保存。
      </p>

      <p class="fp-host">{{ hostLabel }}</p>

      <div v-if="probing" class="fp-state">正在读取主机指纹…</div>

      <div v-else-if="error" class="fp-state fp-state--error" role="alert">
        {{ error }}
        <button class="sk-btn" @click="probe">重试</button>
      </div>

      <template v-else-if="result">
        <dl class="fp-list">
          <div>
            <dt>密钥类型</dt>
            <dd>{{ result.hostKeyType || '未知' }}</dd>
          </div>
          <div>
            <dt>指纹</dt>
            <dd class="fp-value">{{ result.hostKeyFp }}</dd>
          </div>
          <div>
            <dt>SSH 版本</dt>
            <dd>{{ result.serverVersion || '未知' }}</dd>
          </div>
        </dl>

        <p v-if="result.matchesSaved === false" class="fp-warn">
          注意：这次探测到的指纹和已保存的 <code>{{ result.savedFp }}</code> 不一致。
          若目标主机未重装系统，可能存在中间人风险，请核实后再继续。
        </p>
        <p v-else-if="result.matchesSaved === true" class="fp-ok">
          与已保存的指纹一致。
        </p>

        <div class="fp-how">
          <b>怎么核对</b>
          <ul>
            <li>云服务器：在控制台的「密钥对 / SSH 密钥」页面查看主机公钥指纹</li>
            <li>在可信终端登录目标主机后执行 <code>ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub</code></li>
            <li>装机时记录过指纹：直接和上面的值逐字比对</li>
          </ul>
        </div>

        <label class="fp-confirm">
          <input v-model="confirmed" type="checkbox" />
          <span>我已从可信渠道核对过，上述指纹与目标主机一致。保存后将自动测试连接。</span>
        </label>
      </template>
    </div>

    <template #footer>
      <button class="sk-btn" :disabled="saving" @click="close">取消</button>
      <button
        v-if="result"
        class="sk-btn"
        :disabled="probing || saving"
        @click="probe"
      >重新探测</button>
      <button
        class="sk-btn sk-btn-primary"
        :disabled="!result || !confirmed || saving"
        @click="save"
      >{{ saving ? '处理中…' : '确认并保存' }}</button>
    </template>
  </el-dialog>
</template>

<style scoped>
.fp-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.fp-lead {
  margin: 0;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.7;
}

.fp-host {
  margin: 0;
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text);
}

.fp-state {
  padding: 20px 0;
  text-align: center;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.fp-state--error {
  color: var(--danger);
}

.fp-list {
  margin: 0;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg-subtle);
}

.fp-list > div {
  display: flex;
  gap: 14px;
  padding: 5px 0;
}

.fp-list dt {
  flex: none;
  width: 76px;
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

.fp-list dd {
  margin: 0;
  flex: 1;
  min-width: 0;
  font-size: var(--fs-sm);
  color: var(--text);
  word-break: break-all;
}

.fp-value {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.6;
  user-select: all;
}

.fp-warn {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-md);
  background: var(--warn-soft);
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.7;
}

.fp-ok {
  margin: 0;
  color: var(--success);
  font-size: var(--fs-xs);
}

.fp-how {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.8;
}

.fp-how b {
  color: var(--text);
}

.fp-how ul {
  margin: 4px 0 0;
  padding-left: 18px;
}

.fp-how code,
.fp-warn code {
  padding: 1px 5px;
  border-radius: 3px;
  background: var(--bg-card);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
}

.fp-confirm {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: var(--fs-sm);
  color: var(--text);
  cursor: pointer;
}

.fp-confirm input {
  margin-top: 3px;
  flex: none;
}
</style>
