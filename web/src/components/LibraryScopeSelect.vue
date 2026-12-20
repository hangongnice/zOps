<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { getMyTeams, type Team } from '@/api/team'
import { useEdition } from '@/composables/useEdition'
import { toErrorText } from '@/api/http'
const teamId = defineModel<number | null>({ required: true })
const { personal } = useEdition()
const teams = ref<Team[]>([])
const error = ref('')
onMounted(async () => {
  if (personal.value) return
  try {
    const result = await getMyTeams()
    if (result.code !== 0) throw new Error(result.message)
    teams.value = result.data.filter(t => t.myRole === 'ADMIN' || t.myRole === 'OPERATOR')
  } catch (e) { error.value = toErrorText(e, '无法读取可共享团队') }
})
</script>
<template>
  <label v-if="!personal" class="library-visibility">
    <span>可见范围</span>
    <select v-model="teamId" aria-label="可见范围">
      <option :value="null">仅自己</option>
      <option v-if="teamId != null && !teams.some(t => t.id === teamId)" :value="teamId">团队 #{{ teamId }}</option>
      <option v-for="team in teams" :key="team.id" :value="team.id">{{ team.name }}</option>
    </select>
    <span v-if="error" role="alert">{{ error }}</span>
  </label>
</template>

<style scoped>
.library-visibility { display:grid; gap:7px; min-width:0; font-size:14px; color:var(--text); }
.library-visibility select {
  box-sizing: border-box;
  min-width: 0;
  width: 100%;
  height: 36px;
  padding: 0 12px;
  color: var(--text);
  background-color: var(--bg-input);
  border: 1px solid var(--border-strong);
  border-radius: 9px;
  font: inherit;
  text-overflow: ellipsis;
}
.library-visibility [role="alert"] { color:var(--danger); font-size:13px; }
</style>
