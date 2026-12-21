import { ref } from 'vue'

/**
 * 「修改密码」弹窗的全局单例开关：
 * 顶部用户菜单与个人主页的更多操作都可以唤起同一个弹窗（App.vue 中挂载一次）。
 */
const visible = ref(false)

export function openPasswordDialog(): void {
  visible.value = true
}

export function closePasswordDialog(): void {
  visible.value = false
}

export function usePasswordDialog() {
  return { passwordDialogVisible: visible, openPasswordDialog, closePasswordDialog }
}
