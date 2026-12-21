import { toApiError } from '@/api/http'
import type { ApiError } from '@/api/http'

/** 清空响应式字段错误对象（保留对象引用，避免模板/响应式丢失） */
export function clearFieldErrors(errors: Record<string, string>): void {
  for (const key of Object.keys(errors)) {
    delete errors[key]
  }
}

/** 删除单个字段的服务端错误 */
export function clearFieldError(errors: Record<string, string>, field: string): void {
  if (field in errors) delete errors[field]
}

/**
 * 把服务端 40001 的 data.fieldErrors 映射到表单字段错误。
 * 返回归一化后的 ApiError 与成功映射的字段数量；未匹配的字段由调用方用顶部提示兜底。
 */
export function applyServerFieldErrors(
  error: unknown,
  errors: Record<string, string>,
  allowedFields: readonly string[],
): { apiError: ApiError; mapped: number } {
  const apiError = toApiError(error)
  let mapped = 0
  for (const [field, message] of Object.entries(apiError.fieldErrors)) {
    if (message && allowedFields.includes(field)) {
      errors[field] = message
      mapped += 1
    }
  }
  return { apiError, mapped }
}
