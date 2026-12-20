<script setup lang="ts">
import {ref, nextTick} from 'vue'
import {useMotion, animateSurface, type MotionChoice} from './motion'
import RIcon from './RIcon.vue'

const {preference, effective, saved, choose} = useMotion()
const options = [
  {id:'comfort',name:'舒适',icon:'activity'},
  {id:'reduced',name:'精简',icon:'sliders-horizontal'},
] as const
const stage = ref<HTMLElement>()
const side = ref(false)
function play() {
  side.value=!side.value
  if(effective.value==='reduced')return
  animateSurface(stage.value,[
    {transform:'scale(.975)',opacity:.7},
    {transform:'scale(1)',opacity:1}
  ],330)
}
function set(id:MotionChoice) {
  choose(id)
  void nextTick(play)
}
</script>
<template>
  <section class="motion-demo" aria-labelledby="motion-title">
    <div>
      <h3 id="motion-title">界面动效</h3>
      <p>默认使用舒适动效，选择仅保存在当前浏览器。</p>
      <div class="motion-options" role="group" aria-label="界面动效">
        <button type="button" v-for="option in options" :key="option.id" :aria-pressed="preference===option.id"
          @click="set(option.id)"><RIcon :name="option.icon" :size="16"/>{{option.name}}</button>
      </div>
      <p role="status">{{preference==='comfort'?'保留切页、菜单、图表和触控反馈。':'直接切换界面，保留必要的状态提示。'}}</p>
      <p v-if="!saved">浏览器存储不可用，当前选择仅在本次页面生效。</p>
    </div>
    <button type="button" class="motion-stage" @click="play" aria-label="预览动效">
      <span class="motion-mini" ref="stage" :class="{second:side}" aria-hidden="true">
       <span class="mini-nav"><i/><i/><i/></span>
       <span class="mini-content" :key="String(side)"><i/><i/><i/></span>
      </span>
      <span><RIcon name="refresh-cw" :size="14"/> 预览动效</span>
    </button>
  </section>
</template>
<style scoped>
.motion-demo{display:grid;grid-template-columns:1fr 192px;align-items:center;gap:22px;margin-top:22px;padding-top:22px;border-top:1px solid var(--border-faint);text-align:left}
.motion-demo h3{margin:0;color:var(--text);font-size:16px}
.motion-demo p{color:var(--text-muted);margin:6px 0;font-size:13px;line-height:1.6}
.motion-options{display:flex;flex-wrap:wrap;gap:7px;margin:14px 0 10px}
.motion-options button,.motion-stage{display:inline-flex;align-items:center;justify-content:center;gap:6px;padding:0 13px;min-height:38px;font:500 13px var(--font-sans);border:1px solid var(--border);border-radius:10px;color:var(--text-secondary);background:var(--bg-card);cursor:pointer}
.motion-options button:hover,.motion-stage:hover{border-color:var(--accent-border);color:var(--accent)}
.motion-options button[aria-pressed=true]{background:var(--accent-soft);color:var(--accent);border-color:var(--accent-border)}
.motion-stage{flex-direction:column;gap:10px;padding:16px;background:var(--surface-head)}
.motion-stage>span:last-child{display:flex;align-items:center;gap:5px;color:var(--accent)}
.motion-mini{width:145px;height:80px;border-radius:10px;background:var(--bg-card);box-shadow:var(--rz-shadow);border:1px solid var(--border);display:grid;gap:7px;grid-template-columns:35px 1fr;padding:10px}
.mini-nav{display:grid;grid-template-rows:repeat(3,14px);gap:7px;position:relative}
.mini-nav::before{content:'';position:absolute;inset:0 0 auto;height:14px;background:var(--primary-gloss);border-radius:5px}
.mini-nav i,.mini-content i{background:var(--bg-inset);border-radius:5px}
.second .mini-nav::before{transform:translateY(42px)}
.mini-content{display:grid;grid-template-columns:repeat(2,1fr);gap:5px}
.mini-content i:first-child{grid-column:1/-1;background:var(--accent-soft)}
.second .mini-content i:first-child{grid-column:1;grid-row:1/3}
:root[data-motion=comfort] .mini-nav::before{transition:transform .38s cubic-bezier(.18,.82,.24,1.06)}
:root[data-motion=comfort] .mini-content{animation:preview .42s cubic-bezier(.2,.8,.2,1)}
@keyframes preview{from{opacity:.25;transform:translateX(-8px)}}
@media(max-width:830px){.motion-demo{grid-template-columns:minmax(0,1fr)}.motion-options button{padding-inline:9px;min-height:44px}.motion-stage{flex-direction:row;gap:18px;max-width:100%}}
@media(max-width:410px){.motion-stage{flex-wrap:wrap}.motion-options button{padding-inline:6px}}
</style>
