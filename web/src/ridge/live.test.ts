import { describe, it, expect } from 'vitest'
import { mergeWindow, spark, liveTrend } from './live'
import type { HostSummary, LiveSample, LiveSnapshot } from '@/api/monitor'

const at=(seconds:number)=>new Date(1700000000000+seconds*1000).toISOString()
function point(t:number,id:number,cpu:number|null,mem:number|null=null): LiveSample{
  return {at:at(t),hostId:id,cpu,mem,disk:40}
}
describe('总览实时采样',()=>{
 it('窗口边界包含同轮 3500ms 和恰好 30 秒的主机，下一毫秒剔除',()=>{
  const atMs=(ms:number)=>new Date(1700000000000+ms).toISOString()
  const samples=[
   {hostId:'1',at:atMs(0),cpu:0,mem:null},
   {hostId:1,at:atMs(3500),cpu:10,mem:20,disk:0},
   {hostId:2,at:atMs(3501),cpu:null,mem:null},
   {hostId:3,at:atMs(30000),cpu:null,mem:40,disk:60},
   {hostId:3,at:atMs(33501),cpu:null,mem:null,disk:null},
  ]
  expect(liveTrend(samples)).toEqual([
   {at:atMs(3500),hosts:2,cpu:5,mem:20,disk:0},
   {at:atMs(3501),hosts:2,cpu:5,mem:20,disk:0},
   {at:atMs(30000),hosts:3,cpu:5,mem:30,disk:30},
   {at:atMs(33501),hosts:0,cpu:null,mem:null,disk:null},
  ])
  expect(liveTrend([])).toEqual([])
 })
 it('同轮采样按主机去重，零值参与均值，缺测留空',()=>{
  expect(liveTrend([point(0,1,99),point(1,1,0),point(2,2,20,42),point(12,1,null)])).toEqual([
   {at:at(2),cpu:10,mem:42,disk:40,hosts:2},{at:at(12),cpu:20,mem:42,disk:40,hosts:2}
  ])
 })
 it('错峰采样复用各主机的最近读数，超过 30 秒移除',()=>{
  const values=liveTrend([point(0,1,32.7),point(3,2,5.8),point(6,3,1.1),point(9,1,32.7),point(12,2,5.8),point(43,2,4)])
  expect(values.slice(1,3).map(v=>v.cpu?.toFixed(1))).toEqual(['13.2','13.2'])
  expect(values.at(-1)).toMatchObject({hosts:1,cpu:4})
 })
 it('移除过期和越权的历史记录，重取的时间段只保留一份',()=>{
  const next:LiveSnapshot={start:at(307),end:at(322),summary:{hosts:[{hostId:1} as HostSummary],online:1,offline:0,openAlerts:0,unknown:0,total:1},samples:[point(307,1,32)]}
  const old=[point(21,1,20),point(22,1,10),point(24,2,20),point(307,1,30)]
  const window=mergeWindow(old,next)
  expect(window).toEqual([point(22,1,10),point(307,1,32)])
  expect(mergeWindow(window,next)).toEqual(window)
 })
 it('中断和缺失采样不画成连续变化',()=>{
  expect(spark([point(0,1,0)],'cpu')).toBe('')
  expect(spark([point(0,1,0),point(12,1,null),point(24,1,2)],'cpu')).toBe('')
  expect(spark([point(0,1,0),point(12,1,4),point(70,1,2)],'cpu').match(/M/g)).toHaveLength(2)
 })
})
