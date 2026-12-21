import { onBeforeUnmount, ref } from 'vue'

/**
 * 邮箱验证码发送按钮的 60s 倒计时（秒数由后端 cooldownSeconds 决定，默认 60）。
 * 页面卸载时自动清理定时器。
 */
export function useEmailCodeCountdown() {
  const countdown = ref(0)
  let timer: number | null = null

  function clearTimer(): void {
    if (timer !== null) {
      window.clearInterval(timer)
      timer = null
    }
  }

  function start(seconds: number): void {
    clearTimer()
    const total = Math.max(1, Math.ceil(Number(seconds) || 60))
    countdown.value = total
    timer = window.setInterval(() => {
      countdown.value -= 1
      if (countdown.value <= 0) {
        countdown.value = 0
        clearTimer()
      }
    }, 1000)
  }

  function stop(): void {
    clearTimer()
    countdown.value = 0
  }

  onBeforeUnmount(clearTimer)

  return { countdown, start, stop }
}
