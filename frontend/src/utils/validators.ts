/** 与接口文档保持一致的前端校验规则（仅用于体验，后端仍会独立校验）。 */

export const USERNAME_REGEX = /^[A-Za-z0-9_]{3,20}$/
export const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/
export const EMAIL_CODE_REGEX = /^\d{6}$/

export const USERNAME_MIN_LENGTH = 3
export const USERNAME_MAX_LENGTH = 20
export const NICKNAME_MAX_LENGTH = 30
export const BIO_MAX_LENGTH = 500
export const TITLE_MAX_LENGTH = 100
export const DESCRIPTION_MAX_LENGTH = 500
export const EMAIL_MAX_LENGTH = 254

/** 接口文档中的保留用户名：不可注册 */
export const RESERVED_USERNAMES: readonly string[] = [
  'me',
  'admin',
  'administrator',
  'root',
  'system',
  'null',
  'undefined',
]

export const AVATAR_EXTENSIONS: readonly string[] = ['jpg', 'jpeg', 'png', 'gif', 'webp']
export const AVATAR_MAX_BYTES = 50 * 1024 * 1024

export function charLength(value: string): number {
  return Array.from(value).length
}

/** 用户名仅去除首尾空白、保留注册/登录时输入的字母大小写（唯一性与登录匹配不区分大小写，由后端列排序规则保证） */
export function normalizeUsername(value: string): string {
  return (value || '').trim()
}

export function validateUsername(value: string): string {
  const normalized = normalizeUsername(value)
  if (!normalized) return '请输入用户名'
  if (!USERNAME_REGEX.test(normalized)) return '用户名需为 3–20 位字母、数字或下划线'
  if (RESERVED_USERNAMES.includes(normalized.toLowerCase())) return '该用户名为系统保留，请更换一个'
  return ''
}

export function validateNickname(value: string): string {
  const trimmed = (value || '').trim()
  if (!trimmed) return '请填写昵称'
  if (charLength(trimmed) > NICKNAME_MAX_LENGTH) return `昵称不能超过 ${NICKNAME_MAX_LENGTH} 个字符`
  return ''
}

export function validateEmail(value: string): string {
  const trimmed = (value || '').trim()
  if (!trimmed) return '请填写邮箱'
  if (trimmed.length > EMAIL_MAX_LENGTH || !EMAIL_REGEX.test(trimmed)) return '请输入有效的邮箱地址'
  return ''
}

export function validatePassword(value: string): string {
  if (!value) return '请设置密码'
  // 与后端 Jakarta @Size 一致按 UTF-16 code unit 计数（即 value.length）；
  // 若按码点计数，含 emoji 的密码可能出现前端通过、后端 40001 的偏差。
  const length = value.length
  if (length < 8 || length > 32) return '密码长度需为 8–32 位'
  return ''
}

export function validateConfirmPassword(password: string, confirm: string): string {
  if (!confirm) return '请再次输入密码'
  if (password !== confirm) return '两次输入的密码不一致'
  return ''
}

export function validateEmailCode(value: string): string {
  const trimmed = (value || '').trim()
  if (!trimmed) return '请输入邮箱验证码'
  if (!EMAIL_CODE_REGEX.test(trimmed)) return '验证码为 6 位数字'
  return ''
}

export function validateBio(value: string): string {
  if (charLength(value || '') > BIO_MAX_LENGTH) return `简介不能超过 ${BIO_MAX_LENGTH} 个字符`
  return ''
}

export function validateMediaTitle(value: string): string {
  const trimmed = (value || '').trim()
  if (!trimmed) return '标题不能为空'
  if (charLength(trimmed) > TITLE_MAX_LENGTH) return `标题不能超过 ${TITLE_MAX_LENGTH} 个字符`
  return ''
}

export function validateMediaDescription(value: string): string {
  if (charLength(value || '') > DESCRIPTION_MAX_LENGTH) {
    return `描述不能超过 ${DESCRIPTION_MAX_LENGTH} 个字符`
  }
  return ''
}
