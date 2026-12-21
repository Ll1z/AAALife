import type {
  FriendApplyVO,
  FriendRequestsResult,
  FriendStatusVO,
  FriendsResult,
  RemoveFriendResult,
} from '@/types/api'
import { request } from './http'

/**
 * 第 2 期好友体系接口（docs/10 §3）。
 * 全部要求普通用户登录：走现有 Axios 实例 → 自动携带 Authorization；
 * 401 由 http.ts 的单飞 refresh + 重试 / 登录跳转统一处理；409 等业务错误以 ApiError 抛出，
 * 由页面展示服务端 message 并重新拉取状态。
 */

/** 好友列表：{ items: FriendVO[], total }（只包含当前登录用户自己的好友） */
export function listFriends(): Promise<FriendsResult> {
  return request<FriendsResult>({ url: '/friends', method: 'GET' })
}

/** 待处理的好友申请：{ incoming, outgoing }（仅 PENDING） */
export function listFriendRequests(): Promise<FriendRequestsResult> {
  return request<FriendRequestsResult>({ url: '/friends/requests', method: 'GET' })
}

/** 与目标用户的关系状态：NONE / PENDING_OUTGOING / PENDING_INCOMING / FRIEND */
export function getFriendStatus(userId: number): Promise<FriendStatusVO> {
  return request<FriendStatusVO>({ url: `/friends/status/${userId}`, method: 'GET' })
}

/** 发送好友申请：{ toUserId }（当前用户取自 JWT；不能加自己 / 管理员） */
export function sendFriendRequest(toUserId: number): Promise<FriendApplyVO> {
  return request<FriendApplyVO>({
    url: '/friends/requests',
    method: 'POST',
    data: { toUserId },
  })
}

/** 同意好友申请（仅接收方）：成功后同事务建立双向好友关系 */
export function acceptFriendRequest(id: number): Promise<FriendApplyVO> {
  return request<FriendApplyVO>({ url: `/friends/requests/${id}/accept`, method: 'POST' })
}

/** 拒绝好友申请（仅接收方）：不建立好友关系 */
export function rejectFriendRequest(id: number): Promise<FriendApplyVO> {
  return request<FriendApplyVO>({ url: `/friends/requests/${id}/reject`, method: 'POST' })
}

/** 撤销自己发出的好友申请（仅发送方） */
export function cancelFriendRequest(id: number): Promise<FriendApplyVO> {
  return request<FriendApplyVO>({ url: `/friends/requests/${id}/cancel`, method: 'POST' })
}

/**
 * 删除好友（任意一方）：删除双向 friend_relation。
 * 注意路径参数是对方 userId（不是 friend_relation 主键），返回 { friendId }。
 */
export function removeFriend(userId: number): Promise<RemoveFriendResult> {
  return request<RemoveFriendResult>({ url: `/friends/${userId}`, method: 'DELETE' })
}
