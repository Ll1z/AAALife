<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { WarningFilled } from '@element-plus/icons-vue'
import AuthShell from '@/components/AuthShell.vue'
import { sendEmailCode } from '@/api/auth'
import { toApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useEmailCodeCountdown } from '@/composables/useEmailCodeCountdown'
import { resolveSafeRedirect } from '@/router/redirect'
import { applyServerFieldErrors, clearFieldError, clearFieldErrors } from '@/utils/forms'
import {
  normalizeUsername,
  validateConfirmPassword,
  validateEmail,
  validateEmailCode,
  validateNickname,
  validatePassword,
  validateUsername,
} from '@/utils/validators'

type TabName = 'login' | 'register'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const activeTab = ref<TabName>(route.query.tab === 'register' ? 'register' : 'login')

/* ------------------------------ 登录表单 ------------------------------ */

const loginFormRef = ref<FormInstance>()
const loginForm = reactive({ username: '', password: '' })
const loginErrors = reactive<Record<string, string>>({})
const loginFormError = ref('')
const loginBusy = ref(false)

const loginRules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: ['blur', 'change'] }],
  password: [{ required: true, message: '请输入密码', trigger: ['blur', 'change'] }],
}

/* ------------------------------ 注册表单 ------------------------------ */

const registerFormRef = ref<FormInstance>()
const registerForm = reactive({
  username: '',
  nickname: '',
  email: '',
  emailCode: '',
  password: '',
  confirmPassword: '',
})
const registerErrors = reactive<Record<string, string>>({})
const registerFormError = ref('')
const registerBusy = ref(false)
const sendingCode = ref(false)

const { countdown: codeCountdown, start: startCodeCountdown, stop: stopCodeCountdown } =
  useEmailCodeCountdown()
/** 记录最近一次发送验证码的邮箱：改邮箱后允许立即重新发送（服务端按邮箱维度冷却） */
const lastCodeEmail = ref('')

function ruleValidator(check: (value: string) => string) {
  return (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
    const message = check(String(value ?? ''))
    if (message) callback(new Error(message))
    else callback()
  }
}

// 说明：必填项声明 required（async-validator 才会对空值执行自定义校验），
// 不设置 rule.message —— 否则 async-validator 会用固定 message 覆盖 validator 返回的更精确错误文案。
const registerRules: FormRules = {
  username: [
    {
      required: true,
      validator: ruleValidator(validateUsername),
      trigger: ['blur', 'change'],
    },
  ],
  nickname: [
    {
      required: true,
      validator: ruleValidator(validateNickname),
      trigger: ['blur', 'change'],
    },
  ],
  email: [
    {
      required: true,
      validator: ruleValidator(validateEmail),
      trigger: ['blur', 'change'],
    },
  ],
  emailCode: [
    {
      required: true,
      validator: ruleValidator(validateEmailCode),
      trigger: ['blur', 'change'],
    },
  ],
  password: [
    {
      required: true,
      validator: ruleValidator(validatePassword),
      trigger: ['blur', 'change'],
    },
  ],
  confirmPassword: [
    {
      required: true,
      validator: ruleValidator((value) => validateConfirmPassword(registerForm.password, value)),
      trigger: ['blur', 'change'],
    },
  ],
}

/* ------------------------------ 通用小工具 ------------------------------ */

function clearLoginField(field: 'username' | 'password'): void {
  clearFieldError(loginErrors, field)
  if (loginFormError.value) loginFormError.value = ''
}

function clearRegisterField(field: string): void {
  clearFieldError(registerErrors, field)
  if (registerFormError.value) registerFormError.value = ''
}

function clearAllErrors(): void {
  clearFieldErrors(loginErrors)
  clearFieldErrors(registerErrors)
  loginFormError.value = ''
  registerFormError.value = ''
}

async function validateFieldQuietly(form: FormInstance | undefined, field: string): Promise<boolean> {
  if (!form) return false
  try {
    const result = await form.validateField(field)
    return result === true
  } catch {
    return false
  }
}

/* ------------------------------ Tab 切换 ------------------------------ */

function switchTab(tab: TabName): void {
  if (activeTab.value === tab) return
  activeTab.value = tab
  clearAllErrors()
  const query: Record<string, string> = {}
  if (tab === 'register') query.tab = 'register'
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : undefined
  if (redirect) query.redirect = redirect
  void router.replace({ name: 'login', query })
}

watch(
  () => route.query.tab,
  (tab) => {
    const next: TabName = tab === 'register' ? 'register' : 'login'
    if (next !== activeTab.value) {
      activeTab.value = next
      clearAllErrors()
    }
  },
)

// 修改密码后，若确认密码已填写，实时重新校验一致性
watch(
  () => registerForm.password,
  () => {
    if (!registerForm.confirmPassword || !registerFormRef.value) return
    const result = registerFormRef.value.validateField('confirmPassword')
    if (result) void result.catch(() => undefined)
  },
)

/* ------------------------------ 输入处理 ------------------------------ */

function onLoginUsernameInput(value: string): void {
  loginForm.username = value.toLowerCase()
  clearLoginField('username')
}

function onRegisterUsernameInput(value: string): void {
  registerForm.username = value.toLowerCase()
  clearRegisterField('username')
}

function onRegisterEmailInput(value: string): void {
  clearRegisterField('email')
  // 更换邮箱后，解除针对旧邮箱的本地倒计时（服务端仍会按邮箱做冷却）
  const normalized = value.trim().toLowerCase()
  if (lastCodeEmail.value && normalized !== lastCodeEmail.value && codeCountdown.value > 0) {
    stopCodeCountdown()
    lastCodeEmail.value = ''
  }
}

function onRegisterCodeInput(value: string): void {
  registerForm.emailCode = value.replace(/\D/g, '').slice(0, 6)
  clearRegisterField('emailCode')
}

/* ------------------------------ 发送注册验证码 ------------------------------ */

async function handleSendRegisterCode(): Promise<void> {
  if (sendingCode.value || codeCountdown.value > 0 || registerBusy.value) return
  clearRegisterField('emailCode')
  registerFormError.value = ''

  const emailValid = await validateFieldQuietly(registerFormRef.value, 'email')
  if (!emailValid) return

  const email = registerForm.email.trim()
  sendingCode.value = true
  try {
    const result = await sendEmailCode({ email, purpose: 'REGISTER' })
    const cooldown = Number(result?.cooldownSeconds) || 60
    lastCodeEmail.value = email.toLowerCase()
    startCodeCountdown(cooldown)
    const minutes = Math.max(1, Math.round((Number(result?.expiresInSeconds) || 600) / 60))
    ElMessage.success(`验证码已发送至 ${email}，${minutes} 分钟内有效`)
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40901) {
      registerErrors.email = apiError.message || '该邮箱已被注册'
    } else if (apiError.code === 42900 || apiError.status === 429) {
      // 契约：429 的业务码是 42900，data.retryAfterSeconds 为剩余冷却秒数
      const wait = Math.max(1, Number(apiError.data?.retryAfterSeconds) || 60)
      lastCodeEmail.value = email.toLowerCase()
      startCodeCountdown(wait)
      registerErrors.emailCode = apiError.message || '发送太频繁，请稍后重试'
    } else if (apiError.code === 40010) {
      registerErrors.emailCode = apiError.message || '验证码错误或已过期'
    } else {
      const { mapped } = applyServerFieldErrors(error, registerErrors, ['email', 'emailCode'])
      if (!mapped) registerFormError.value = apiError.message || '验证码发送失败，请稍后重试'
    }
    ElMessage.error(apiError.message || '验证码发送失败，请稍后重试')
  } finally {
    sendingCode.value = false
  }
}

/* ------------------------------ 提交登录 ------------------------------ */

async function handleLogin(): Promise<void> {
  if (loginBusy.value) return
  clearFieldErrors(loginErrors)
  loginFormError.value = ''

  const valid = await loginFormRef.value?.validate().catch(() => false)
  if (!valid) return

  loginBusy.value = true
  try {
    const user = await auth.login({
      username: normalizeUsername(loginForm.username),
      password: loginForm.password,
    })
    ElMessage.success(`欢迎回来，${user.nickname || user.username}`)
    const redirect = resolveSafeRedirect(route.query.redirect)
    await router.replace(redirect ?? { name: 'profile', params: { username: user.username } })
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40110) {
      loginErrors.password = apiError.message || '用户名或密码错误'
    } else if (apiError.code === 40310) {
      loginFormError.value = apiError.message || '管理员账号请使用后台登录入口'
    } else {
      const { mapped } = applyServerFieldErrors(error, loginErrors, ['username', 'password'])
      if (!mapped) loginFormError.value = apiError.message || '登录失败，请稍后重试'
    }
    ElMessage.error(apiError.message || '登录失败，请稍后重试')
  } finally {
    loginBusy.value = false
  }
}

/* ------------------------------ 提交注册 ------------------------------ */

async function handleRegister(): Promise<void> {
  if (registerBusy.value || sendingCode.value) return
  clearFieldErrors(registerErrors)
  registerFormError.value = ''

  const valid = await registerFormRef.value?.validate().catch(() => false)
  if (!valid) return

  registerBusy.value = true
  try {
    const user = await auth.register({
      username: normalizeUsername(registerForm.username),
      nickname: registerForm.nickname.trim(),
      email: registerForm.email.trim(),
      password: registerForm.password,
      emailCode: registerForm.emailCode.trim(),
    })
    ElMessage.success(`欢迎加入 AAALife，${user.nickname || user.username}`)
    const redirect = resolveSafeRedirect(route.query.redirect)
    await router.replace(redirect ?? { name: 'profile', params: { username: user.username } })
  } catch (error) {
    const apiError = toApiError(error)
    let mapped = 0
    if (apiError.code === 40900) {
      registerErrors.username = apiError.message || '用户名已被使用'
      mapped = 1
    } else if (apiError.code === 40901) {
      registerErrors.email = apiError.message || '邮箱已被注册'
      mapped = 1
    } else if (apiError.code === 40010) {
      registerErrors.emailCode = apiError.message || '验证码错误或已过期'
      mapped = 1
    } else {
      mapped = applyServerFieldErrors(error, registerErrors, [
        'username',
        'nickname',
        'email',
        'emailCode',
        'password',
        'confirmPassword',
      ]).mapped
    }
    if (!mapped) registerFormError.value = apiError.message || '注册失败，请稍后重试'
    ElMessage.error(apiError.message || '注册失败，请稍后重试')
  } finally {
    registerBusy.value = false
  }
}
</script>

<template>
  <AuthShell>
    <div class="auth-head">
      <p class="auth-eyebrow">WELCOME TO AAALIFE</p>
      <h2 class="auth-title">
        {{ activeTab === 'login' ? '好久不见，回来看看。' : '初次见面，很高兴认识你。' }}
      </h2>
      <p class="auth-subtitle">
        {{
          activeTab === 'login'
            ? '登录后，继续收藏你的日常与心动瞬间。'
            : '创建一个小小的拾光主页，把日常收进一册温柔里。'
        }}
      </p>
    </div>

    <div class="auth-tabs" role="tablist" aria-label="登录或注册">
      <span class="auth-tabs__thumb" :class="{ 'is-right': activeTab === 'register' }" aria-hidden="true"></span>
      <button
        id="auth-tab-login"
        type="button"
        role="tab"
        class="auth-tab"
        :class="{ 'is-active': activeTab === 'login' }"
        :aria-selected="activeTab === 'login'"
        aria-controls="auth-panel-login"
        :tabindex="activeTab === 'login' ? 0 : -1"
        @click="switchTab('login')"
      >
        登录
      </button>
      <button
        id="auth-tab-register"
        type="button"
        role="tab"
        class="auth-tab"
        :class="{ 'is-active': activeTab === 'register' }"
        :aria-selected="activeTab === 'register'"
        aria-controls="auth-panel-register"
        :tabindex="activeTab === 'register' ? 0 : -1"
        @click="switchTab('register')"
      >
        注册
      </button>
    </div>

    <!-- ================= 登录 ================= -->
    <el-form
      v-show="activeTab === 'login'"
      id="auth-panel-login"
      ref="loginFormRef"
      class="auth-form"
      :model="loginForm"
      :rules="loginRules"
      label-position="top"
      novalidate
      role="tabpanel"
      aria-labelledby="auth-tab-login"
      @submit.prevent="handleLogin"
    >
      <el-form-item label="用户名" prop="username" :error="loginErrors.username">
        <el-input
          v-model="loginForm.username"
          name="username"
          placeholder="输入你的用户名"
          size="large"
          autocomplete="username"
          :maxlength="20"
          @input="onLoginUsernameInput"
        />
      </el-form-item>

      <el-form-item label="密码" prop="password" :error="loginErrors.password">
        <el-input
          v-model="loginForm.password"
          name="password"
          type="password"
          show-password
          placeholder="输入你的密码"
          size="large"
          autocomplete="current-password"
          :maxlength="32"
          @input="clearLoginField('password')"
        />
      </el-form-item>

      <div class="auth-forgot">
        <RouterLink :to="{ name: 'reset-password' }" class="auth-link">忘记密码？</RouterLink>
      </div>

      <div v-if="loginFormError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ loginFormError }}</span>
      </div>

      <el-button
        class="auth-submit"
        type="primary"
        size="large"
        native-type="submit"
        :loading="loginBusy"
        :disabled="loginBusy"
      >
        {{ loginBusy ? '正在登录…' : '进入我的拾光集' }}
      </el-button>

      <p class="auth-alt">
        还没有账号？
        <button type="button" class="auth-text-btn" @click="switchTab('register')">立即注册</button>
      </p>
    </el-form>

    <!-- ================= 注册 ================= -->
    <el-form
      v-show="activeTab === 'register'"
      id="auth-panel-register"
      ref="registerFormRef"
      class="auth-form"
      :model="registerForm"
      :rules="registerRules"
      label-position="top"
      novalidate
      role="tabpanel"
      aria-labelledby="auth-tab-register"
      @submit.prevent="handleRegister"
    >
      <div class="auth-field-row">
        <el-form-item label="用户名" prop="username" :error="registerErrors.username">
          <el-input
            v-model="registerForm.username"
            name="username"
            placeholder="3–20 位字母/数字/下划线"
            size="large"
            autocomplete="username"
            :maxlength="20"
            @input="onRegisterUsernameInput"
          />
        </el-form-item>
        <el-form-item label="昵称" prop="nickname" :error="registerErrors.nickname">
          <el-input
            v-model="registerForm.nickname"
            name="nickname"
            placeholder="大家怎么称呼你"
            size="large"
            autocomplete="nickname"
            :maxlength="30"
            @input="clearRegisterField('nickname')"
          />
        </el-form-item>
      </div>

      <el-form-item label="邮箱" prop="email" :error="registerErrors.email">
        <el-input
          v-model="registerForm.email"
          name="email"
          type="email"
          placeholder="name@example.com"
          size="large"
          autocomplete="email"
          :maxlength="254"
          @input="onRegisterEmailInput"
        />
      </el-form-item>

      <el-form-item label="邮箱验证码" prop="emailCode" :error="registerErrors.emailCode">
        <div class="code-row">
          <el-input
            v-model="registerForm.emailCode"
            name="emailCode"
            placeholder="输入 6 位数字验证码"
            size="large"
            inputmode="numeric"
            autocomplete="one-time-code"
            :maxlength="6"
            @input="onRegisterCodeInput"
          />
          <el-button
            class="send-code-btn"
            :loading="sendingCode"
            :disabled="codeCountdown > 0 || sendingCode || registerBusy"
            @click="handleSendRegisterCode"
          >
            {{
              sendingCode
                ? '发送中…'
                : codeCountdown > 0
                  ? `${codeCountdown}s 后重发`
                  : '获取验证码'
            }}
          </el-button>
        </div>
      </el-form-item>

      <div class="auth-field-row">
        <el-form-item label="密码" prop="password" :error="registerErrors.password">
          <el-input
            v-model="registerForm.password"
            name="password"
            type="password"
            show-password
            placeholder="设置 8–32 位密码"
            size="large"
            autocomplete="new-password"
            :maxlength="32"
            @input="clearRegisterField('password')"
          />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirmPassword" :error="registerErrors.confirmPassword">
          <el-input
            v-model="registerForm.confirmPassword"
            name="confirmPassword"
            type="password"
            show-password
            placeholder="再输入一次密码"
            size="large"
            autocomplete="new-password"
            :maxlength="32"
            @input="clearRegisterField('confirmPassword')"
          />
        </el-form-item>
      </div>

      <p class="field-note">
        用户名注册后不可修改；密码长度 8–32 位，建议混合字母与数字。
      </p>

      <div v-if="registerFormError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ registerFormError }}</span>
      </div>

      <el-button
        class="auth-submit"
        type="primary"
        size="large"
        native-type="submit"
        :loading="registerBusy"
        :disabled="registerBusy || sendingCode"
      >
        {{ registerBusy ? '正在创建账号…' : '注册并进入拾光集' }}
      </el-button>

      <p class="auth-alt">
        已有账号？
        <button type="button" class="auth-text-btn" @click="switchTab('login')">直接登录</button>
      </p>
    </el-form>
  </AuthShell>
</template>

<style scoped>
.field-note {
  margin: -4px 2px 14px;
}
</style>
