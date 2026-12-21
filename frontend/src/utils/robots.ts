/** 管理员页面禁止被搜索引擎收录：进入 /admin/** 时切换 robots meta，离开时恢复 index。 */
export function setRobotsNoindex(enabled: boolean): void {
  if (typeof document === 'undefined') return
  let meta = document.querySelector<HTMLMetaElement>('meta[name="robots"]')
  if (!meta) {
    meta = document.createElement('meta')
    meta.name = 'robots'
    document.head.appendChild(meta)
  }
  meta.content = enabled ? 'noindex,nofollow' : 'index,follow'
}
