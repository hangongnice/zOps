import { expect, it } from 'vitest'
import { computed, ref } from 'vue'
import { firstBy, groupBy, sameTargets } from './rowIndex'

it('索引始终匹配当前快照的首条记录及原序分组，切换工作区和原地改键后也一样', () => {
  const rows = ref<{ id: number, name: string }[]>([])
  const index = computed(() => firstBy(rows.value, x => x.id))
  const groups = computed(() => groupBy(rows.value, x => x.id))
  let seed = 20261215
  const next = (bound: number) => (seed = Math.imul(seed, 1664525) + 1013904223 >>> 0) % bound
  for (let step = 0; step < 512; step++) {
    if (!rows.value.length || step % 7 === 0) rows.value = []
    else if (step % 3 === 0) rows.value[next(rows.value.length)].id = next(7)
    else if (step % 3 === 1) rows.value.reverse()
    else rows.value.splice(next(rows.value.length), 1)
    for (let i = next(8); i > 0; i--) rows.value.push({ id: next(7), name: String(step) + '/' + i })
    for (let id = 0; id <= 7; id++) {
      const expected = rows.value.filter(x => x.id === id)
      expect(index.value.get(id), 'step ' + step).toBe(expected[0])
      expect(groups.value.get(id) ?? []).toEqual(expected)
    }
  }
})

it('确认前后必须是同一组互异目标，任意排列有效，重复和替换均失效', () => {
  const variants: (number | string)[][] = [[]]
  for (const first of [1, 2, '9007199254740993'])
    for (const second of [1, 2, '9007199254740993'])
      for (const third of [1, 2, '9007199254740993']) variants.push([first, second, third])
  for (const a of variants) for (const b of variants) {
    const expected = a.length === b.length && a.every((id, i) =>
      a.indexOf(id) === i && b.filter(x => x === id).length === 1)
    expect(sameTargets(Object.freeze(a), Object.freeze(b))).toBe(expected)
  }
})
