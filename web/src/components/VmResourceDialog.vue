<script setup lang="ts">
import { ref, watch } from 'vue'
import { listHostFiles, type RemoteEntry } from '@/api/fileTransfer'
import { toErrorText } from '@/api/http'
import { createVmNetwork, createVmPool, type CreateVmNetworkRequest } from '@/api/vm'
import { ElMessage } from '@/plugins/element-plus'
import VmCreateDialog from './VmCreateDialog.vue'

const props = defineProps<{ kind: 'network' | 'pool'; hostId: number | null }>()
const emit = defineEmits<{ created: [kind: 'network' | 'pool', name: string, hostId: number] }>()
const open = defineModel<boolean>({ required: true })
const defaults = (): CreateVmNetworkRequest => ({
  name: '', type: 'nat', cidr: '192.168.100.0/24', gateway: '192.168.100.1',
  dhcpStart: '192.168.100.2', dhcpEnd: '192.168.100.254', device: '', autostart: true, description: '',
})
const form = ref(defaults())
const poolPath = ref('')
const busy = ref(false)
const error = ref('')
const directory = ref('')
const directories = ref<RemoteEntry[]>([])
const browseError = ref('')
const browsing = ref(false)
let browseVersion = 0

watch(open, (visible) => {
  ++browseVersion
  directory.value = ''
  directories.value = []
  browsing.value = false
  browseError.value = ''
  if (!visible) return
  form.value = defaults()
  poolPath.value = ''
  error.value = ''
})

async function browse(path: string) {
  if (!props.hostId) return
  const version = ++browseVersion
  directory.value = path
  directories.value = []
  browsing.value = true
  browseError.value = ''
  try {
    const response = await listHostFiles(props.hostId, path)
    if (response.code !== 0) throw new Error(response.message || '读取目录失败')
    if (version === browseVersion) directories.value = (response.data ?? []).filter((entry) => entry.dir && !entry.restricted)
  } catch (e) {
    if (version === browseVersion) browseError.value = toErrorText(e, '读取目录失败')
  } finally {
    if (version === browseVersion) browsing.value = false
  }
}

function chooseDirectory() {
  poolPath.value = directory.value
  directory.value = ''
  ++browseVersion
}

async function save() {
  const hostId = props.hostId
  if (!hostId || busy.value) return
  const kind = props.kind
  const values = { ...form.value, name: form.value.name.trim(), device: form.value.device.trim() }
  error.value = ''
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(values.name)) {
    error.value = '名称须以字母或数字开头，限 64 字符，可包含点、下划线和短横线'
    return
  }
  if (kind === 'pool' && !poolPath.value.trim().startsWith('/')) {
    error.value = '请输入目标主机上的绝对目录路径'
    return
  }
  busy.value = true
  try {
    const response = kind === 'network'
      ? await createVmNetwork(hostId, values)
      : await createVmPool(hostId, {
          name: values.name, path: poolPath.value.trim(), autostart: values.autostart, description: values.description,
        })
    if (response.code !== 0) throw new Error(response.message || '创建失败')
    if (response.data) ElMessage.warning(response.data)
    else ElMessage.success(`${kind === 'network' ? '虚拟网络' : '存储池'}「${values.name}」已创建`)
    open.value = false
    emit('created', kind, values.name, hostId)
  } catch (e) {
    error.value = toErrorText(e, '创建失败')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <VmCreateDialog v-model="open" :title="kind === 'network' ? '创建虚拟网络' : '创建存储池'" :busy="busy" form-id="vm-resource-form" width="min(560px, 94vw)">
    <form id="vm-resource-form" class="vm-create-form" @submit.prevent="save">
      <div class="vm-create-field">
        <label for="vm-resource-name">名称</label>
        <el-input id="vm-resource-name" v-model="form.name" maxlength="64" :disabled="busy" />
      </div>

      <template v-if="kind === 'network'">
        <div class="vm-create-field">
          <span id="vm-network-type">类型</span>
          <el-radio-group v-model="form.type" aria-labelledby="vm-network-type" :disabled="busy">
            <el-radio-button value="nat">NAT</el-radio-button>
            <el-radio-button value="bridge">Bridge</el-radio-button>
            <el-radio-button value="macvtap">Macvtap</el-radio-button>
          </el-radio-group>
        </div>
        <template v-if="form.type === 'nat'">
          <div class="vm-create-field">
            <label for="vm-network-cidr">网络 CIDR</label>
            <el-input id="vm-network-cidr" v-model="form.cidr" :disabled="busy" />
          </div>
          <div class="vm-create-field">
            <label for="vm-network-gateway">网关</label>
            <el-input id="vm-network-gateway" v-model="form.gateway" :disabled="busy" />
          </div>
          <div class="vm-create-field">
            <label for="vm-network-dhcp-start">DHCP 起始地址</label>
            <el-input id="vm-network-dhcp-start" v-model="form.dhcpStart" :disabled="busy" />
          </div>
          <div class="vm-create-field">
            <label for="vm-network-dhcp-end">DHCP 结束地址</label>
            <el-input id="vm-network-dhcp-end" v-model="form.dhcpEnd" :disabled="busy" />
          </div>
        </template>
        <div v-else class="vm-create-field">
          <label for="vm-network-device">{{ form.type === 'bridge' ? '已有网桥' : '物理网卡' }}</label>
          <el-input id="vm-network-device" v-model="form.device" :placeholder="form.type === 'bridge' ? '例如 br0' : '例如 eno1'" :disabled="busy" />
        </div>
      </template>

      <template v-else>
        <div class="vm-create-field">
          <span>类型</span>
          <el-tag effect="plain">本地目录</el-tag>
        </div>
        <div class="vm-create-field">
          <label for="vm-pool-path">路径</label>
          <div class="vm-path-row">
            <el-input id="vm-pool-path" v-model="poolPath" placeholder="/var/lib/libvirt/images" :disabled="busy" />
            <el-button :disabled="busy" @click="browse(poolPath.trim().startsWith('/') ? poolPath.trim().replace(/\/$/, '') || '/' : '/')">选择目录</el-button>
          </div>
          <section v-if="directory" class="vm-directory" aria-label="主机目录">
            <div class="vm-path-row">
              <el-button v-if="directory !== '/'" link type="primary" :disabled="busy" @click="browse(directory.slice(0, directory.lastIndexOf('/')) || '/')">上一级</el-button>
              <span class="vm-directory-path">{{ directory }}</span>
              <el-button link type="primary" :disabled="busy || browsing || !!browseError" @click="chooseDirectory">使用此目录</el-button>
              <el-button link :disabled="busy" @click="directory = ''; ++browseVersion">关闭</el-button>
            </div>
            <span v-if="browsing" role="status">正在读取目录…</span>
            <span v-else-if="browseError" role="alert">{{ browseError }}</span>
            <ul v-else-if="directories.length">
              <li v-for="entry in directories" :key="entry.name">
                <el-button link :disabled="busy" @click="browse(directory.replace(/\/$/, '') + '/' + entry.name)">{{ entry.name }}</el-button>
              </li>
            </ul>
          </section>
        </div>
      </template>

      <el-checkbox v-model="form.autostart" :disabled="busy">开机自启</el-checkbox>
      <div class="vm-create-field">
        <label for="vm-resource-description">描述</label>
        <el-input id="vm-resource-description" v-model="form.description" type="textarea" :rows="3" maxlength="500" :disabled="busy" />
      </div>
      <p v-if="error" class="vm-create-error" role="alert">{{ error }}</p>
    </form>
  </VmCreateDialog>
</template>

<style scoped>
.vm-path-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.vm-directory {
  padding: 10px 12px;
  border: 1px solid var(--card-border);
  border-radius: 6px;
}
.vm-directory .vm-path-row {
  flex-wrap: wrap;
}
.vm-directory-path {
  flex: 1;
  overflow-wrap: anywhere;
}
.vm-directory ul {
  max-height: 180px;
  overflow: auto;
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}
</style>
