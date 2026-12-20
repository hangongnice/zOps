import { http, type ApiResult } from './http'

export interface ScheduledTask {
  id: number
  name: string
  groupName: string | null
  cronExpr: string
  nextPlannedAt?: string | null
  hostId: number
  command: string
  enabled: number
  createdBy: string
  lastRunAt: string | null
  lastSuccess: number | null
  lastResult: string | null
}

export interface TaskImportResult {
  imported: number
  skipped: string[]
}

export interface ScheduleRun {
  id: string
  trigger: 'MANUAL' | 'SCHEDULED'
  state: 'RUNNING' | 'NOT_RUN' | 'SUCCESS' | 'FAILED' | 'UNKNOWN'
  startedAt: string
  result: string | null
}
export interface TaskRunView { taskId: number; taskName: string; currentHostId: number; run: ScheduleRun }
export const listRecentScheduleRuns = () => http.get<never, ApiResult<TaskRunView[]>>('/schedules/runs')
export const listScheduleRuns = (id: number) => http.get<never, ApiResult<ScheduleRun[]>>(`/schedules/${id}/runs`)

export const listSchedules = () =>
  http.get<never, ApiResult<ScheduledTask[]>>('/schedules')

export const createSchedule = (body: Partial<ScheduledTask>) =>
  http.post<never, ApiResult<ScheduledTask>>('/schedules', body)

export const updateSchedule = (id: number, body: Partial<ScheduledTask>) =>
  http.put<never, ApiResult<ScheduledTask>>(`/schedules/${id}`, body)

export const deleteSchedule = (id: number) =>
  http.delete<never, ApiResult<null>>(`/schedules/${id}`)

export const runScheduleNow = (id: number) =>
  http.post<never, ApiResult<{ success: boolean; uncertain?: boolean; result: string; runAt: string }>>(
    `/schedules/${id}/run`,
    undefined,
    { timeout: 45_000 },
  )

/** 导入任务包；同名任务会被跳过。 */
export const importSchedules = (items: Partial<ScheduledTask>[]) =>
  http.post<never, ApiResult<TaskImportResult>>('/schedules/import', items, { timeout: 60_000 })
