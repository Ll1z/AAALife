<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { WarningFilled } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { usePasswordDialog } from '@/composables/usePasswordDialog'
import { toApiError } from '@/api/http'
import { applyServerFieldErrors, clearFieldErrors } from '@/utils/forms'
import { validateConfirmPassword, validatePassword } from '@/utils/validators'

const auth = useAuthStore()
const router = useRouter()
const { passwordDialogVisible, closePasswordDialog } = usePasswordDialog()

const formRef = ref<FormInstance>()
const form = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const serverErrors = reactive<Record<string, string>>({})
const formError = ref('')
const saving = ref(false)

function fieldValidator(check: (value: string) => string) {
  return (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
    const message = check(String(value ?? ''))
    if (message) callback(new Error(message))
    else callback()
  }
}

const rules: FormRules = {
  oldPassword: [
    {
      required: true,
      validator: (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
        if (!String(value ?? '')) callback(new Error('请输入当前密码'))
        else callback()
      },
      trigger: ['blur', 'change'],
    },
  ],
  newPassword: [
    {
      required: true,
      validator: (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
        const next = String(value ?? '')
        const message = validatePassword(next)
        if (message) {
          callback(new Error(message))
          return
        }
        if (form.oldPassword && next === form.oldPassword) {
          callback(new Error('新密码不能与当前密码相同'))
          return
        }
        callback()
      },
      trigger: ['blur', 'change'],
    },
  ],
  confirmPassword: [
    {
      required: true,
      validator: fieldValidator((value) => validateConfirmPassword(form.newPassword, value)),
      trigger: ['blur', 'change'],
    },
  ],
}

watch(passwordDialogVisible, (open) => {
  if (!open) return
  form.oldPassword = ''
  form.newPassword = ''
  form.confirmPassword = ''
  clearFieldErrors(serverErrors)
  formError.value = ''
  void nextTick(() => formRef.value?.clearValidate())
})

watch(
  () => form.newPassword,
  () => {
    if (!form.confirmPassword || !formRef.value) return
    const result = formRef.value.validateField('confirmPassword')
    if (result) void result.catch(() => undefined)
  },
)

// 登录态失效（例如刷新失败被重定向）时自动收起弹窗
watch(
  () => auth.isAuthenticated,
  (authenticated) => {
    if (!authenticated) closePasswordDialog()
  },
)

function clearServerError(field: string): void {
  if (field in serverErrors) delete serverErrors[field]
  if (formError.value) formError.value = ''
}

function close(): void {
  if (saving.value) return
  closePasswordDialog()
}

function handleBeforeClose(done: () => void): void {
  if (saving.value) {
    ElMessage.info('正在提交，请稍候…')
    return
  }
  done()
}

async function handleSubmit(): Promise<void> {
  if (saving.value) return
  clearFieldErrors(serverErrors)
  formError.value = ''

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    await auth.changePassword({
      oldPassword: form.oldPassword,
      newPassword: form.newPassword,
    })
    closePasswordDialog()
    ElMessage.success('密码已修改，请使用新密码重新登录')
    await router.replace({ name: 'login' })
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40012) {
      serverErrors.oldPassword = apiError.message || '当前密码不正确'
    } else {
      const { mapped } = applyServerFieldErrors(error, serverErrors, [
        'oldPassword',
        'newPassword',
        'confirmPassword',
      ])
      if (!mapped) formError.value = apiError.message || '修改失败，请稍后重试'
    }
    ElMessage.error(apiError.message || '修改失败，请稍后重试')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="passwordDialogVisible"
    class="app-dialog password-dialog"
    width="min(520px, 94vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :before-close="handleBeforeClose"
  >
    <template #header>
      <div class="dialog-heading">
        <p class="dialog-eyebrow">SECURITY</p>
        <h2 class="dialog-title">修改密码</h2>
        <p class="dialog-sub">修改成功后，全部设备上的登录状态都会失效，请使用新密码重新登录。</p>
      </div>
    </template>

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      novalidate
      @submit.prevent="handleSubmit"
    >
      <el-form-item label="当前密码" prop="oldPassword" :error="serverErrors.oldPassword || ''">
        <el-input
          v-model="form.oldPassword"
          name="oldPassword"
          type="password"
          show-password
          placeholder="输入当前使用的密码"
          autocomplete="current-password"
          :maxlength="32"
          @input="clearServerError('oldPassword')"
        />
      </el-form-item>

      <el-form-item label="新密码" prop="newPassword" :error="serverErrors.newPassword || ''">
        <el-input
          v-model="form.newPassword"
          name="newPassword"
          type="password"
          show-password
          placeholder="设置 8–32 位新密码"
          autocomplete="new-password"
          :maxlength="32"
          @input="clearServerError('newPassword')"
        />
      </el-form-item>

      <el-form-item
        label="确认新密码"
        prop="confirmPassword"
        :error="serverErrors.confirmPassword || ''"
      >
        <el-input
          v-model="form.confirmPassword"
          name="confirmPassword"
          type="password"
          show-password
          placeholder="再输入一次新密码"
          autocomplete="new-password"
          :maxlength="32"
          @input="clearServerError('confirmPassword')"
        />
      </el-form-item>

      <p class="field-note">
        新密码长度 8–32 位，且不能与当前密码相同；建议混合字母、数字与符号。
      </p>

      <div v-if="formError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ formError }}</span>
      </div>

      <div class="dialog-actions">
        <el-button class="btn-soft" :disabled="saving" @click="close">取消</el-button>
        <el-button type="primary" native-type="submit" :loading="saving" :disabled="saving">
          {{ saving ? '正在修改…' : '确认修改' }}
        </el-button>
      </div>
    </el-form>
  </el-dialog>
</template>

<style scoped>
.password-dialog :deep(.el-form-item) {
  margin-bottom: 16px;
}
</style>
