<script setup lang="ts">
withDefaults(defineProps<{ name:string; size?:number }>(),{size:18})
</script>
<template>
 <svg class="rz-i" :width="size" :height="size" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round"><use :href="'#i-'+name"/></svg>
</template>
