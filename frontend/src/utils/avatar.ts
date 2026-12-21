import { getExtension } from './format'
import { AVATAR_EXTENSIONS, AVATAR_MAX_BYTES } from './validators'

/**
 * 头像上传前端预校验（接口文档：仅 jpg/jpeg/png/gif/webp，≤50 MiB，单张图片）。
 * 返回空字符串表示通过。最终以服务端校验为准。
 */
export function validateAvatarFile(file: File | null | undefined): string {
  if (!file) return '请选择一张头像图片'
  if (file.size === 0) return '文件内容为空，请重新选择'
  const ext = getExtension(file.name)
  if (!AVATAR_EXTENSIONS.includes(ext)) return '头像仅支持 JPG / PNG / GIF / WebP 格式'
  if (file.size > AVATAR_MAX_BYTES) return '头像文件不能超过 50 MB'
  return ''
}
