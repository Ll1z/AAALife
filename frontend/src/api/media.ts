import type { AxiosProgressEvent } from 'axios'
import type {
  MediaVO,
  UpdateMediaPayload,
  UploadRules,
  Visibility,
} from '@/types/api'
import { request } from './http'

/** 上传规则（扩展名白名单 / 大小上限 / 单次最大数量 / accept） */
export function getUploadRules(): Promise<UploadRules> {
  return request<UploadRules>({ url: '/meta/upload-rules', method: 'GET' })
}

/** 素材详情（可选登录） */
export function getMediaDetail(id: number): Promise<MediaVO> {
  return request<MediaVO>({ url: `/media/${id}`, method: 'GET' })
}

export interface UploadMediaOptions {
  file: File
  visibility: Visibility
  /** 不传或空白时由后端默认取原文件名（去扩展名）；前端调用方按此规则决定是否传 */
  title?: string
  description?: string
  onProgress?: (percent: number) => void
}

/**
 * 上传单个素材：multipart/form-data，字段 file / visibility / title / description。
 * 不设超时（大视频可能上传很久）；进度通过 onUploadProgress 回调。
 */
export function uploadMedia(options: UploadMediaOptions): Promise<MediaVO> {
  const form = new FormData()
  form.append('file', options.file)
  form.append('visibility', options.visibility)
  if (options.title !== undefined) form.append('title', options.title)
  if (options.description !== undefined) form.append('description', options.description)

  return request<MediaVO>({
    url: '/media',
    method: 'POST',
    data: form,
    timeout: 0,
    onUploadProgress: (event: AxiosProgressEvent) => {
      if (!options.onProgress) return
      if (event.total && event.total > 0) {
        const percent = Math.round((event.loaded / event.total) * 100)
        // 99% 封顶，等后端返回成功后再显示 100%，避免进度条先满却仍在处理
        options.onProgress(Math.min(99, Math.max(0, percent)))
      }
    },
  })
}

/**
 * 编辑素材标题 / 描述 / 可见范围。
 * 契约要求三个字段全部必填；快速改可见范围时也必须带完整 title/description。
 */
export function updateMedia(id: number, payload: UpdateMediaPayload): Promise<MediaVO> {
  return request<MediaVO>({ url: `/media/${id}`, method: 'PATCH', data: payload })
}

/** 删除素材（无回收站；仅上传者本人可删） */
export function deleteMedia(id: number): Promise<{ id: number }> {
  return request<{ id: number }>({ url: `/media/${id}`, method: 'DELETE' })
}
