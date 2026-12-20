<script setup lang="ts">
import {computed,inject} from 'vue'
import type {Ref} from 'vue'
import RIcon from './RIcon.vue'
import {pageSymbols} from './navigation'
const page=inject<Readonly<Ref<string>>|null>('ridge-current-page',null)
const mark=computed(()=>pageSymbols.get(page?.value||''))
</script>
<template>
 <span class="view-mark" v-if="mark" :data-area="mark.area" aria-hidden="true"><RIcon :name="mark.icon" :size="22"/></span>
</template>
