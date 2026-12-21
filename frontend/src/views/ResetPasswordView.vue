<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { ArrowLeft, WarningFilled } from '@element-plus/icons-vue'
import AuthShell from '@/components/AuthShell.vue'
import { resetPassword, sendEmailCode } from '@/api/auth'
import { toApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useEmailCodeCountdown } from '@/composables/useEmailCodeCountdown'
import { applyServerFieldErrors, clearFieldError, clearFieldErrors } from '@/utils/forms'
import {
  validateConfirmPassword,
  validateEmail,
  validateEmailCode,
  validatePassword,
} from '@/utils/validators'

const router = useRouter()
const auth = useAuthStore()

const formRef = ref<FormInstance>()
const form = reactive({ email: '', emailCode: '', newPassword: '', confirmPassword: '' })
const errors = reactive<Record<string, string>>({})
const formError = ref('')
const busy = ref(false)
const sendingCode = ref(false)

const { countdown: codeCountdown, start: startCodeCountdown, stop: stopCodeCountdown } =
  useEmailCodeCountdown()
const lastCodeEmail = ref('')

function ruleValidator(check: (value: string) => string) {
  return (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
    const message = check(String(value ?? ''))
    if (message) callback(new Error(message))
    else callback()
  }
}

// 必填项必须同时声明 required：空值时 async-validator 才会给出中文必填提示并阻止提交
const rules: FormRules = {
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
  newPassword: [
    {
      required: true,
      validator: ruleValidator(validatePassword),
      trigger: ['blur', 'change'],
    },
  ],
  confirmPassword: [
    {
      required: true,
      validator: ruleValidator((value) => validateConfirmPassword(form.newPassword, value)),
      trigger: ['blur', 'change'],
    },
  ],
}

function clearField(field: 'email' | 'emailCode' | 'newPassword' | 'confirmPassword'): void {
  clearFieldError(errors, field)
  if (formError.value) formError.value = ''
}

function onEmailInput(value: string): void {
  clearField('email')
  const normalized = value.trim().toLowerCase()
  if (lastCodeEmail.value && normalized !== lastCodeEmail.value && codeCountdown.value > 0) {
    stopCodeCountdown()
    lastCodeEmail.value = ''
  }
}

function onCodeInput(value: string): void {
  form.emailCode = value.replace(/\D/g, '').slice(0, 6)
  clearField('emailCode')
}

watch(
  () => form.newPassword,
  () => {
    if (!form.confirmPassword || !formRef.value) return
    const result = formRef.value.validateField('confirmPassword')
    if (result) void result.catch(() => undefined)
  },
)

async function handleSendCode(): Promise<void> {
  if (sendingCode.value || codeCountdown.value > 0 || busy.value) return
  clearFieldErrors(errors)
  formError.value = ''
  try {
    const valid = await formRef.value?.validateField('email')
    if (valid !== true) return
  } catch {
    return
  }

  const email = form.email.trim()
  sendingCode.value = true
  try {
    const result = await sendEmailCode({ email, purpose: 'RESET_PASSWORD' })
    const cooldown = Number(result?.cooldownSeconds) || 60
    lastCodeEmail.value = email.toLowerCase()
    startCodeCountdown(cooldown)
    const minutes = Math.max(1, Math.round((Number(result?.expiresInSeconds) || 600) / 60))
    // 按契约：未注册邮箱同样返回成功，避免枚举；提示语保持中性
    ElMessage.success(`若该邮箱已注册，验证码已发送，请查收邮箱（${minutes} 分钟内有效）`)
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 42900 || apiError.status === 429) {
      // 契约：429 的业务码是 42900，data.retryAfterSeconds 为剩余冷却秒数
      const wait = Math.max(1, Number(apiError.data?.retryAfterSeconds) || 60)
      lastCodeEmail.value = email.toLowerCase()
      startCodeCountdown(wait)
      errors.emailCode = apiError.message || '发送太频繁，请稍后再试'
    } else if (apiError.code === 40010) {
      errors.emailCode = apiError.message || '验证码错误或已过期'
    } else {
      const { mapped } = applyServerFieldErrors(error, errors, ['email', 'emailCode'])
      if (!mapped) formError.value = apiError.message || '验证码发送失败，请稍后重试'
    }
    ElMessage.error(apiError.message || '验证码发送失败，请稍后重试')
  } finally {
    sendingCode.value = false
  }
}

async function handleSubmit(): Promise<void> {
  if (busy.value || sendingCode.value) return
  clearFieldErrors(errors)
  formError.value = ''

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  busy.value = true
  try {
    await resetPassword({
      email: form.email.trim(),
      emailCode: form.emailCode.trim(),
      newPassword: form.newPassword,
    })
    // 重置密码会撤销该用户全部 Refresh Token 并清除 Cookie；若浏览器里恰好还有登录态，也同步清空
    auth.clearAuth()
    ElMessage.success('密码已重置，请使用新密码登录')
    await router.replace({ name: 'login' })
  } catch (error) {
    const apiError = toApiError(error)
    let mapped = 0
    if (apiError.code === 40010) {
      errors.emailCode = apiError.message || '验证码错误或已过期'
      mapped = 1
    } else {
      mapped = applyServerFieldErrors(error, errors, [
        'email',
        'emailCode',
        'newPassword',
        'confirmPassword',
      ]).mapped
    }
    if (!mapped) formError.value = apiError.message || '重置失败，请稍后重试'
    ElMessage.error(apiError.message || '重置失败，请稍后重试')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <AuthShell
    eyebrow="AAALIFE · 拾光集"
    headline-top="别着急，"
    headline-bottom="钥匙一直在这里。"
    caption="验证注册邮箱、重设密码，很快就能回到你的拾光集。"
  >
    <RouterLink :to="{ name: 'login' }" class="auth-back">
      <el-icon><ArrowLeft /></el-icon>
      返回登录
    </RouterLink>

    <div class="auth-head">
      <p class="auth-eyebrow">RESET PASSWORD</p>
      <h2 class="auth-title">找回你的拾光钥匙</h2>
      <p class="auth-subtitle">
        输入注册邮箱获取 6 位验证码，验证通过后即可设置新密码。为保护隐私，未注册邮箱也会收到同样的提示。
      </p>
    </div>

    <el-form
      ref="formRef"
      class="auth-form"
      :model="form"
      :rules="rules"
      label-position="top"
      novalidate
      @submit.prevent="handleSubmit"
    >
      <el-form-item label="注册邮箱" prop="email" :error="errors.email">
        <el-input
          v-model="form.email"
          name="email"
          type="email"
          placeholder="name@example.com"
          size="large"
          autocomplete="email"
          :maxlength="254"
          @input="onEmailInput"
        />
      </el-form-item>

      <el-form-item label="邮箱验证码" prop="emailCode" :error="errors.emailCode">
        <div class="code-row">
          <el-input
            v-model="form.emailCode"
            name="emailCode"
            placeholder="输入 6 位数字验证码"
            size="large"
            inputmode="numeric"
            autocomplete="one-time-code"
            :maxlength="6"
            @input="onCodeInput"
          />
          <el-button
            class="send-code-btn"
            :loading="sendingCode"
            :disabled="codeCountdown > 0 || sendingCode || busy"
            @click="handleSendCode"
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
        <el-form-item label="新密码" prop="newPassword" :error="errors.newPassword">
          <el-input
            v-model="form.newPassword"
            name="newPassword"
            type="password"
            show-password
            placeholder="设置 8–32 位新密码"
            size="large"
            autocomplete="new-password"
            :maxlength="32"
            @input="clearField('newPassword')"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword" :error="errors.confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            name="confirmPassword"
            type="password"
            show-password
            placeholder="再输入一次新密码"
            size="large"
            autocomplete="new-password"
            :maxlength="32"
            @input="clearField('confirmPassword')"
          />
        </el-form-item>
      </div>

      <p class="field-note">
        验证码 10 分钟内有效且仅可使用一次；重置成功后，其他设备上的登录状态会一并失效。
      </p>

      <div v-if="formError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ formError }}</span>
      </div>

      <el-button
        class="auth-submit"
        type="primary"
        size="large"
        native-type="submit"
        :loading="busy"
        :disabled="busy || sendingCode"
      >
        {{ busy ? '正在重置…' : '确认重置密码' }}
      </el-button>

      <p class="auth-alt">
        想起密码了？
        <RouterLink :to="{ name: 'login' }" class="auth-link">返回登录</RouterLink>
      </p>
    </el-form>
  </AuthShell>
</template>

<style scoped>
.field-note {
  margin: -4px 2px 14px;
}
</style>
