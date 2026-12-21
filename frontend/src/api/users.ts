import type { AxiosProgressEvent } from 'axios'
import type {
  MediaVO,
  PageResult,
  ProfileMediaQuery,
  UpdateProfilePayload,
  UserPrivateVO,
  UserPublicVO,
} from '@/types/api'
import { request } from './http'

/** 当前登录用户（需要登录；一般直接使用 auth store 中的 user，此接口用于主动校准） */
export function getCurrentUser(): Promise<UserPrivateVO> {
  return request<UserPrivateVO>({ url: '/users/me', method: 'GET' })
}

/** 编辑个人资料：仅 nickname / bio */
export function updateMyProfile(payload: UpdateProfilePayload): Promise<UserPrivateVO> {
  return request<UserPrivateVO>({ url: '/users/me', method: 'PATCH', data: payload })
}

/** 上传/更换头像：multipart/form-data，字段名 file；返回更新后的 UserPrivateVO */
export function uploadMyAvatar(
  file: File,
  onProgress?: (percent: number) => void,
): Promise<UserPrivateVO> {
  const form = new FormData()
  form.append('file', file)
  return request<UserPrivateVO>({
    url: '/users/me/avatar',
    method: 'POST',
    data: form,
    // 头像上限 50 MiB，本地网络一般很快；不设硬超时，避免大图慢网被误杀
    timeout: 0,
    onUploadProgress: (event: AxiosProgressEvent) => {
      if (!onProgress) return
      if (event.total && event.total > 0) {
        const percent = Math.round((event.loaded / event.total) * 100)
        onProgress(Math.min(99, Math.max(0, percent)))
      }
    },
  })
}

/** 获取用户公开主页资料（可选登录；isSelf / isFriend 由后端按当前身份计算） */
export function getUserProfile(username: string): Promise<UserPublicVO> {
  return request<UserPublicVO>({
    url: `/users/${encodeURIComponent(username)}`,
    method: 'GET',
  })
}

/** 获取主页素材列表（后端已按权限过滤，前端不做二次过滤） */
export function getUserMedia(
  username: string,
  query: ProfileMediaQuery,
): Promise<PageResult<MediaVO>> {
  return request<PageResult<MediaVO>>({
    url: `/users/${encodeURIComponent(username)}/media`,
    method: 'GET',
    params: query,
  })
}
