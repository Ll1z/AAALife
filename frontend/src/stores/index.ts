import { createPinia } from 'pinia'

/** 全应用共享的 Pinia 实例（路由守卫与 main.ts 使用同一实例，避免 active pinia 时序问题） */
export const pinia = createPinia()
