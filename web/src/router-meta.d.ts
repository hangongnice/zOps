/**
 * 路由 meta 的类型补充。
 *
 * role 写在这个页面自己的路由上：'admin' 只有管理员能看，'user' 只有普通用户能看，
 * 不写（两个角色都能看，例如告警中心这种共享页）。判定逻辑在 router/index.ts 的 beforeEach 里。
 */
declare module 'vue-router' {
  interface RouteMeta {
    requiresAuth?: boolean
    role?: 'admin' | 'user'
  }
}

export {}
