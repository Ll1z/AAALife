import type { MediaVO } from '@/types/api'

/**
 * 触发原文件下载：直接使用后端返回的 downloadUrl。
 * 同源导航会自动携带 HttpOnly access_token Cookie；权限由后端判定。
 * 不拼 token 到 URL，也不经过 fetch（避免大文件占用内存与丢失流式体验）。
 */
export function triggerDownload(media: Pick<MediaVO, 'downloadUrl' | 'originalName'>): void {
  const anchor = document.createElement('a')
  anchor.href = media.downloadUrl
  // 后端会返回 Content-Disposition: attachment; filename*=UTF-8''...，download 仅作兜底
  anchor.download = media.originalName || ''
  anchor.rel = 'noopener'
  anchor.style.display = 'none'
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
}
