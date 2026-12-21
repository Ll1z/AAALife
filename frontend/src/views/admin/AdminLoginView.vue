<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Back, Hide, Key, Lock, User, View, WarningFilled } from '@element-plus/icons-vue'
import { useAdminStore } from '@/stores/admin'
import { resolveSafeAdminRedirect } from '@/router/redirect'
import { toApiError } from '@/api/http'

/**
 * 第 3 期 · 管理台登录（独立深墨 / 暖金视觉）。
 * 只走 POST /api/admin/auth/login；不显示注册/找回密码/默认账号密码；
 * 40120 显示统一错误，42920 按 retryAfterSeconds 倒计时并禁用提交；
 * 成功后只允许安全回跳 /admin 开头路径。
 */
const route = useRoute()
const router = useRouter()
const admin = useAdminStore()

const form = reactive({ username: '', password: '' })
const fieldErrors = reactive({ username: '', password: '' })
const formError = ref('')
const submitting = ref(false)
const showPassword = ref(false)
const lockRemaining = ref(0)
let lockTimer: number | undefined

const usernameInput = ref<HTMLInputElement | null>(null)
const passwordInput = ref<HTMLInputElement | null>(null)

const lockText = computed(() => {
  const total = Math.max(0, lockRemaining.value)
  const minutes = Math.floor(total / 60)
  const seconds = total % 60
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`
})

const submitLabel = computed(() => {
  if (submitting.value) return '正在验证…'
  if (lockRemaining.value > 0) return `请稍后重试（${lockText.value}）`
  return '登录管理台'
})

function clearLockTimer(): void {
  if (lockTimer !== undefined) {
    window.clearInterval(lockTimer)
    lockTimer = undefined
  }
}

function startLockCountdown(seconds: number): void {
  const safeSeconds = Math.max(1, Math.ceil(Number.isFinite(seconds) ? seconds : 60))
  lockRemaining.value = safeSeconds
  clearLockTimer()
  lockTimer = window.setInterval(() => {
    if (lockRemaining.value <= 1) {
      lockRemaining.value = 0
      clearLockTimer()
      // 倒计时结束：清除锁定提示，允许管理员重新尝试
      formError.value = ''
    } else {
      lockRemaining.value -= 1
    }
  }, 1000)
}

function onFieldInput(field: 'username' | 'password'): void {
  fieldErrors[field] = ''
  if (lockRemaining.value === 0) formError.value = ''
}

function validate(): boolean {
  fieldErrors.username = form.username.trim() ? '' : '请输入管理员用户名'
  fieldErrors.password = form.password ? '' : '请输入管理员密码'
  if (fieldErrors.username) {
    usernameInput.value?.focus()
    return false
  }
  if (fieldErrors.password) {
    passwordInput.value?.focus()
    return false
  }
  return true
}

async function handleSubmit(): Promise<void> {
  if (submitting.value || lockRemaining.value > 0) return
  formError.value = ''
  if (!validate()) return

  submitting.value = true
  try {
    await admin.login({ username: form.username.trim(), password: form.password })
    ElMessage.success('登录成功，欢迎回来')
    const target = resolveSafeAdminRedirect(route.query.redirect) ?? '/admin'
    await router.replace(target)
  } catch (error) {
    const apiError = toApiError(error)

    if (apiError.code === 42920 || apiError.status === 429) {
      // 管理员登录限流锁定：展示服务端 message + 倒计时，期间禁用提交
      const rawSeconds = Number(apiError.data?.retryAfterSeconds)
      startLockCountdown(Number.isFinite(rawSeconds) && rawSeconds > 0 ? rawSeconds : 60)
      formError.value = apiError.message || '登录失败次数过多，请稍后再试'
    } else if (
      apiError.status === 400 &&
      (apiError.fieldErrors.username || apiError.fieldErrors.password)
    ) {
      // 40001 参数校验：服务端 fieldErrors 定位到字段
      fieldErrors.username = apiError.fieldErrors.username || ''
      fieldErrors.password = apiError.fieldErrors.password || ''
      if (!fieldErrors.username && !fieldErrors.password) {
        formError.value = apiError.message || '登录参数有误，请检查后重试'
      }
    } else {
      // 40120（统一错误）及其他错误：展示服务端 message
      formError.value = apiError.message || '管理员登录失败，请稍后重试'
      if (apiError.code === 40120) {
        await nextTick()
        passwordInput.value?.focus()
        passwordInput.value?.select()
      }
    }
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  void nextTick(() => usernameInput.value?.focus())
})

onBeforeUnmount(clearLockTimer)
</script>

<template>
  <div class="admin-login">
    <span class="admin-login__watermark" aria-hidden="true">拾</span>
    <span class="admin-login__halo admin-login__halo--a" aria-hidden="true"></span>
    <span class="admin-login__halo admin-login__halo--b" aria-hidden="true"></span>

    <main class="admin-login__shell">
      <!-- 左：管理员入口说明 -->
      <section class="admin-login__intro" aria-label="管理员入口说明">
        <RouterLink :to="{ name: 'admin-login' }" class="admin-login__brand" aria-label="AAALife 拾光集 · 管理台">
          <span class="admin-login__seal" aria-hidden="true">拾</span>
          <span class="admin-login__brand-text">
            <span class="admin-login__brand-name">AAALife <i>拾光集</i></span>
            <span class="admin-login__brand-sub">OPS CONSOLE · 管理台</span>
          </span>
        </RouterLink>

        <p class="admin-eyebrow">ADMINISTRATOR ACCESS · 只读审计台</p>
        <h1 class="admin-login__hero-title">
          <span>AAALife 拾光集</span>
          <em>管理员入口</em>
        </h1>
        <p class="admin-login__lead">
          一盏只读的灯。在这里总览用户、全部素材与好友关系，查看包括私密内容在内的运营全貌；不提供任何修改、删除或上传操作。
        </p>

        <ul class="admin-login__facts">
          <li>
            <span class="admin-login__fact-no">01</span>
            <span>全量素材审计 · 公开 / 仅好友 / 私密均可见</span>
          </li>
          <li>
            <span class="admin-login__fact-no">02</span>
            <span>用户总览与好友关系、申请记录追溯</span>
          </li>
          <li>
            <span class="admin-login__fact-no">03</span>
            <span>独立管理员会话 · 与用户前台鉴权完全隔离</span>
          </li>
        </ul>

        <p class="admin-login__intro-foot">
          仅限管理员访问 · 用户前台不提供任何管理台入口 · 管理台页面禁止搜索引擎收录
        </p>
      </section>

      <!-- 右：登录卡片 -->
      <section class="admin-login__card" aria-labelledby="admin-login-title">
        <div class="admin-login__card-head">
          <p class="admin-eyebrow">SIGN IN</p>
          <h2 id="admin-login-title" class="admin-login__title">管理台登录</h2>
          <p class="admin-login__sub">
            请使用管理员账号进入只读审计台。普通用户账号无法通过此入口登录。
          </p>
        </div>

        <form class="admin-login__form" novalidate @submit.prevent="handleSubmit">
          <div class="admin-login__field">
            <label for="admin-username" class="admin-login__label">管理员用户名</label>
            <div class="admin-login__input-wrap" :class="{ 'is-invalid': Boolean(fieldErrors.username) }">
              <el-icon><User /></el-icon>
              <input
                id="admin-username"
                ref="usernameInput"
                v-model="form.username"
                class="admin-login__input"
                type="text"
                name="username"
                autocomplete="username"
                autocapitalize="none"
                spellcheck="false"
                maxlength="50"
                placeholder="请输入管理员用户名"
                :disabled="submitting"
                :aria-invalid="fieldErrors.username ? 'true' : undefined"
                :aria-describedby="fieldErrors.username ? 'admin-username-error' : undefined"
                @input="onFieldInput('username')"
              />
            </div>
            <p v-if="fieldErrors.username" id="admin-username-error" class="admin-login__field-error" role="alert">
              <el-icon><WarningFilled /></el-icon>
              <span>{{ fieldErrors.username }}</span>
            </p>
          </div>

          <div class="admin-login__field">
            <label for="admin-password" class="admin-login__label">密码</label>
            <div class="admin-login__input-wrap" :class="{ 'is-invalid': Boolean(fieldErrors.password) }">
              <el-icon><Key /></el-icon>
              <input
                id="admin-password"
                ref="passwordInput"
                v-model="form.password"
                class="admin-login__input"
                :type="showPassword ? 'text' : 'password'"
                name="password"
                autocomplete="current-password"
                placeholder="请输入管理员密码"
                :disabled="submitting"
                :aria-invalid="fieldErrors.password ? 'true' : undefined"
                :aria-describedby="fieldErrors.password ? 'admin-password-error' : undefined"
                @input="onFieldInput('password')"
              />
              <button
                type="button"
                class="admin-login__eye"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                :aria-pressed="showPassword"
                :tabindex="0"
                @click="showPassword = !showPassword"
              >
                <el-icon><component :is="showPassword ? Hide : View" /></el-icon>
              </button>
            </div>
            <p v-if="fieldErrors.password" id="admin-password-error" class="admin-login__field-error" role="alert">
              <el-icon><WarningFilled /></el-icon>
              <span>{{ fieldErrors.password }}</span>
            </p>
          </div>

          <div v-if="formError" class="admin-login__error" role="alert" aria-live="assertive">
            <el-icon><WarningFilled /></el-icon>
            <div class="admin-login__error-text">
              <p>{{ formError }}</p>
              <p v-if="lockRemaining > 0" class="admin-login__lock">
                为保护管理员账号，请在 <strong>{{ lockText }}</strong> 后重试
              </p>
            </div>
          </div>

          <button
            id="admin-login-submit"
            type="submit"
            class="admin-btn admin-btn--primary admin-login__submit"
            :disabled="submitting || lockRemaining > 0"
            :aria-busy="submitting ? 'true' : undefined"
          >
            <span v-if="submitting" class="admin-spinner" aria-hidden="true"></span>
            {{ submitLabel }}
          </button>
        </form>

        <div class="admin-login__card-foot">
          <RouterLink :to="{ name: 'root' }" class="admin-login__back">
            <el-icon><Back /></el-icon>
            返回用户版
          </RouterLink>
          <span class="admin-login__secure">
            <el-icon><Lock /></el-icon>
            独立管理员会话 · 仅 /api/admin
          </span>
        </div>
      </section>
    </main>
  </div>
</template>

<style scoped>
.admin-login {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  min-height: 100dvh;
  padding: 40px 32px;
  overflow: hidden;
  background:
    radial-gradient(900px 600px at 88% -6%, rgba(216, 173, 106, 0.16), transparent 62%),
    radial-gradient(760px 540px at 0% 100%, rgba(104, 68, 40, 0.26), transparent 70%),
    linear-gradient(152deg, #191511 0%, #120f0c 52%, #0c0a08 100%);
}

.admin-login::before {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(216, 173, 106, 0.03) 1px, transparent 1px),
    linear-gradient(90deg, rgba(216, 173, 106, 0.03) 1px, transparent 1px);
  background-size: 58px 58px;
  mask-image: radial-gradient(ellipse at 60% 35%, rgba(0, 0, 0, 0.9), transparent 76%);
  -webkit-mask-image: radial-gradient(ellipse at 60% 35%, rgba(0, 0, 0, 0.9), transparent 76%);
}

.admin-login__watermark {
  position: absolute;
  right: -3vw;
  bottom: -14vh;
  z-index: 0;
  font-family: var(--font-cn-display);
  font-size: clamp(340px, 44vw, 660px);
  font-weight: 700;
  line-height: 1;
  color: rgba(216, 173, 106, 0.04);
  pointer-events: none;
  user-select: none;
}

.admin-login__halo {
  position: absolute;
  z-index: 0;
  border-radius: 50%;
  border: 1px solid rgba(216, 173, 106, 0.12);
  pointer-events: none;
}

.admin-login__halo--a {
  width: 560px;
  height: 560px;
  top: -220px;
  right: -140px;
  box-shadow:
    0 0 0 42px rgba(216, 173, 106, 0.022),
    0 0 0 120px rgba(216, 173, 106, 0.014);
}

.admin-login__halo--b {
  width: 320px;
  height: 320px;
  bottom: -170px;
  left: -120px;
  border-style: dashed;
  opacity: 0.7;
}

.admin-login__shell {
  position: relative;
  z-index: 1;
  display: grid;
  grid-template-columns: minmax(0, 1.06fr) minmax(0, 0.86fr);
  align-items: center;
  gap: clamp(30px, 5vw, 74px);
  width: 100%;
  max-width: 1120px;
}

/* ---------------- 左：入口说明 ---------------- */

.admin-login__intro {
  min-width: 0;
  padding: 6px 0;
}

.admin-login__brand {
  display: inline-flex;
  align-items: center;
  gap: 11px;
  margin-bottom: clamp(28px, 5vh, 48px);
  border-radius: 14px;
  outline: none;
}

.admin-login__brand:focus-visible {
  outline: 2px solid var(--adm-gold);
  outline-offset: 4px;
}

.admin-login__seal {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  border-radius: 13px;
  border: 1px solid rgba(216, 173, 106, 0.56);
  background: linear-gradient(145deg, rgba(216, 173, 106, 0.24), rgba(216, 173, 106, 0.04));
  color: var(--adm-gold-strong);
  font-family: var(--font-cn-display);
  font-size: 24px;
  font-weight: 700;
  box-shadow:
    0 0 0 5px rgba(216, 173, 106, 0.05),
    0 16px 32px -20px rgba(0, 0, 0, 0.9);
}

.admin-login__brand-text {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.admin-login__brand-name {
  font-family: var(--font-display);
  font-size: 19px;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: 0.012em;
  color: var(--adm-text);
}

.admin-login__brand-name i {
  font-family: var(--font-sans);
  font-style: normal;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.2em;
  color: var(--adm-muted);
  margin-left: 5px;
}

.admin-login__brand-sub {
  font-family: var(--font-mono);
  font-size: 8.5px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: var(--adm-gold);
}

.admin-login__hero-title {
  margin-top: 14px;
  font-family: var(--font-display);
  font-size: clamp(38px, 4.6vw, 60px);
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: 0.005em;
  color: var(--adm-text);
  text-wrap: balance;
}

.admin-login__hero-title span {
  display: block;
}

.admin-login__hero-title em {
  display: block;
  margin-top: 6px;
  font-family: var(--font-cn-display);
  font-size: 0.72em;
  font-style: normal;
  font-weight: 700;
  letter-spacing: 0.06em;
  color: var(--adm-gold-strong);
}

.admin-login__lead {
  max-width: 450px;
  margin-top: 22px;
  font-size: 13px;
  line-height: 1.95;
  letter-spacing: 0.015em;
  color: var(--adm-text-soft);
}

.admin-login__facts {
  display: flex;
  flex-direction: column;
  gap: 11px;
  max-width: 430px;
  margin-top: 30px;
  padding: 0;
  list-style: none;
}

.admin-login__facts li {
  display: flex;
  align-items: baseline;
  gap: 11px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--adm-border-soft);
  font-size: 12px;
  line-height: 1.65;
  color: var(--adm-text-soft);
}

.admin-login__fact-no {
  flex: none;
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--adm-gold);
}

.admin-login__intro-foot {
  margin-top: 30px;
  font-family: var(--font-mono);
  font-size: 9px;
  line-height: 1.9;
  letter-spacing: 0.045em;
  color: var(--adm-muted-light);
}

/* ---------------- 右：登录卡片 ---------------- */

.admin-login__card {
  position: relative;
  min-width: 0;
  padding: 34px 32px 26px;
  border-radius: 28px;
  border: 1px solid rgba(216, 173, 106, 0.24);
  background:
    radial-gradient(360px 220px at 100% 0%, rgba(216, 173, 106, 0.1), transparent 70%),
    linear-gradient(166deg, rgba(41, 34, 28, 0.97) 0%, rgba(22, 18, 15, 0.985) 100%);
  box-shadow:
    0 44px 96px -44px rgba(0, 0, 0, 0.92),
    0 2px 10px rgba(0, 0, 0, 0.35),
    inset 0 1px 0 rgba(255, 255, 255, 0.07);
  overflow: hidden;
}

.admin-login__card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 28px;
  right: 28px;
  height: 2px;
  background: linear-gradient(90deg, transparent, rgba(216, 173, 106, 0.8), transparent);
}

.admin-login__card-head {
  position: relative;
}

.admin-login__title {
  margin-top: 9px;
  font-family: var(--font-display);
  font-size: 30px;
  font-weight: 700;
  line-height: 1.25;
  letter-spacing: 0.015em;
  color: var(--adm-text);
}

.admin-login__sub {
  margin-top: 8px;
  font-size: 11.5px;
  line-height: 1.8;
  color: var(--adm-muted);
}

.admin-login__form {
  display: flex;
  flex-direction: column;
  gap: 15px;
  margin-top: 24px;
}

.admin-login__label {
  display: block;
  margin-bottom: 7px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--adm-text-soft);
}

.admin-login__input-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 46px;
  padding: 0 8px 0 12px;
  border-radius: 12px;
  border: 1px solid var(--adm-border);
  background: rgba(9, 7, 6, 0.58);
  transition:
    border-color 0.2s ease,
    box-shadow 0.2s ease,
    background-color 0.2s ease;
}

.admin-login__input-wrap > .el-icon {
  flex: none;
  font-size: 15px;
  color: var(--adm-muted);
}

.admin-login__input-wrap:focus-within {
  border-color: var(--adm-gold);
  background: rgba(9, 7, 6, 0.84);
  box-shadow: 0 0 0 3px rgba(216, 173, 106, 0.12);
}

.admin-login__input-wrap.is-invalid {
  border-color: rgba(227, 146, 132, 0.68);
}

.admin-login__input {
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--adm-text);
  font-size: 13.5px;
  letter-spacing: 0.01em;
}

.admin-login__input::placeholder {
  color: var(--adm-muted-light);
}

.admin-login__input:disabled {
  opacity: 0.6;
}

.admin-login__eye {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--adm-muted);
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.admin-login__eye:hover {
  background: rgba(255, 255, 255, 0.06);
  color: var(--adm-gold-soft);
}

.admin-login__eye .el-icon {
  font-size: 15px;
}

.admin-login__field-error {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  margin-top: 6px;
  font-size: 11px;
  line-height: 1.5;
  color: #f1b8ac;
}

.admin-login__field-error .el-icon {
  flex: none;
  margin-top: 2px;
  font-size: 11px;
}

.admin-login__error {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 11px 12px;
  border-radius: 12px;
  border: 1px solid rgba(227, 146, 132, 0.34);
  background: rgba(227, 146, 132, 0.09);
  color: #f0c4bb;
  font-size: 12px;
  line-height: 1.65;
}

.admin-login__error > .el-icon {
  flex: none;
  margin-top: 2px;
  font-size: 14px;
  color: var(--adm-danger);
}

.admin-login__error-text {
  min-width: 0;
}

.admin-login__lock {
  margin-top: 4px;
  font-size: 11px;
  color: var(--adm-gold-soft);
  letter-spacing: 0.01em;
}

.admin-login__lock strong {
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--adm-gold-strong);
  font-variant-numeric: tabular-nums;
}

.admin-login__submit {
  width: 100%;
  height: 46px;
  margin-top: 4px;
  border-radius: 12px;
  font-size: 13.5px;
  letter-spacing: 0.04em;
}

.admin-login__card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin-top: 22px;
  padding-top: 15px;
  border-top: 1px solid var(--adm-border-soft);
}

.admin-login__back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px;
  margin-left: -8px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--adm-text-soft);
  transition:
    color 0.2s ease,
    background-color 0.2s ease;
}

.admin-login__back:hover {
  background: var(--adm-gold-wash);
  color: var(--adm-gold-strong);
}

.admin-login__back .el-icon {
  font-size: 12px;
}

.admin-login__secure {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.02em;
  color: var(--adm-muted-light);
}

.admin-login__secure .el-icon {
  font-size: 10px;
  color: var(--adm-gold);
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 960px) {
  .admin-login {
    align-items: flex-start;
    padding: 28px 20px 36px;
  }

  .admin-login__shell {
    grid-template-columns: minmax(0, 1fr);
    gap: 22px;
    max-width: 560px;
  }

  .admin-login__brand {
    margin-bottom: 22px;
  }

  .admin-login__hero-title {
    margin-top: 10px;
    font-size: 36px;
  }

  .admin-login__lead {
    max-width: none;
    margin-top: 14px;
    font-size: 12.5px;
    line-height: 1.85;
  }

  .admin-login__facts,
  .admin-login__intro-foot {
    display: none;
  }

  .admin-login__card {
    padding: 24px 22px 20px;
    border-radius: 22px;
  }

  .admin-login__title {
    font-size: 26px;
  }

  .admin-login__watermark {
    font-size: 300px;
    bottom: -6vh;
  }
}

@media (max-width: 400px) {
  .admin-login {
    padding: 18px 12px 26px;
  }

  .admin-login__shell {
    gap: 16px;
  }

  .admin-login__brand {
    margin-bottom: 16px;
  }

  .admin-login__seal {
    width: 38px;
    height: 38px;
    border-radius: 11px;
    font-size: 21px;
  }

  .admin-login__brand-name {
    font-size: 17px;
  }

  .admin-login__hero-title {
    font-size: 31px;
  }

  .admin-login__lead {
    font-size: 12px;
    line-height: 1.8;
  }

  .admin-login__card {
    padding: 20px 15px 16px;
    border-radius: 20px;
  }

  .admin-login__title {
    font-size: 24px;
  }

  .admin-login__form {
    margin-top: 18px;
    gap: 13px;
  }

  .admin-login__card-foot {
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
  }

  .admin-login__secure {
    font-size: 8.5px;
  }
}
</style>
