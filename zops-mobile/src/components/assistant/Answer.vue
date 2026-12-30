<script setup lang="ts">
import { computed, h } from 'vue'
import CodeBlock from './CodeBlock.vue'
import { createStreamParser, parseMarkdown, type Inline } from '../../lib/assistant/markdown'
import { choiceReply } from '../../lib/assistant/genui'
const props = defineProps<{ text: string; streaming?: boolean }>()
defineEmits<{ draft: [text: string] }>()
const parse = props.streaming ? createStreamParser() : parseMarkdown
const blocks = computed(() => parse(props.text))
// Only Vue text nodes and explicit markup. Don't inject HTML or open URLs from model output.
const Rich = (p: { parts: Inline[] }) =>
  h(
    'span',
    p.parts.map((t) => {
      if (t.t === 'text') return t.v
      if (t.t === 'a') return h('span', { class: 'blue' }, t.v + ' (' + t.href + ')')
      return h(t.t, {}, t.v)
    })
  )
</script>
<template>
  <div class="answer">
    <template v-for="(b, i) in blocks" :key="i" v-memo="[b]">
      <p v-if="b.type === 'p'"><Rich :parts="b.inlines" /></p>
      <h3 v-else-if="b.type === 'h'"><Rich :parts="b.inlines" /></h3>
      <blockquote v-else-if="b.type === 'quote'"><Rich :parts="b.inlines" /></blockquote>
      <component v-else-if="b.type === 'ul' || b.type === 'ol'" :is="b.type"
        ><li v-for="v in b.items"><Rich :parts="v" /></li
      ></component>
      <CodeBlock v-else-if="b.type === 'code'" :text="b.text" :label="b.lang || '代码'" />
      <div v-else-if="b.type === 'table'" class="ai-table">
        <table>
          <thead>
            <tr>
              <th v-for="v in b.header"><Rich :parts="v" /></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in b.rows">
              <td v-for="v in row"><Rich :parts="v" /></td>
            </tr>
          </tbody>
        </table>
      </div>
      <hr v-else-if="b.type === 'hr'" />
      <template v-else-if="b.type === 'genui'">
        <template v-if="b.spec.type === 'inspection'"
          ><h3>{{ b.spec.name }}</h3>
          <p>{{ b.spec.scheduleText }} · {{ b.spec.focus }}</p></template
        >
        <template v-else
          ><h3>{{ b.spec.title }}</h3>
          <p v-if="b.spec.description">{{ b.spec.description }}</p>
          <button
            v-if="'options' in b.spec"
            v-for="o in b.spec.options"
            class="ai-choice"
            @click="$emit('draft', choiceReply(o))"
          >
            {{ o.label }}<small>{{ o.desc }}</small>
          </button>
          <p v-else-if="b.spec.type === 'form'" v-for="f in b.spec.fields">
            {{ f.label }} · {{ f.placeholder }}
          </p>
        </template>
      </template>
    </template>
  </div>
</template>
