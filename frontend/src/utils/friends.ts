import { ElMessageBox } from 'element-plus'
import type { FriendStatus } from '@/types/api'

/** 主页好友操作区的动作标识（用于按钮 loading 与防重复） */
export type FriendAction = 'send' | 'cancel' | 'accept' | 'reject' | 'remove'

export const FRIEND_STATUS_LABEL: Record<FriendStatus, string> = {
  NONE: '未添加好友',
  PENDING_OUTGOING: '已发送好友申请',
  PENDING_INCOMING: '对方已发送好友申请',
  FRIEND: '已是好友',
}

/**
 * 删除好友二次确认（主页与好友管理页共用）。
 * 明确提示：解除后双方将看不到对方的仅好友可见素材。
 */
export async function confirmRemoveFriend(displayName: string): Promise<boolean> {
  try {
    await ElMessageBox.confirm(
      `解除与「${displayName}」的好友关系后，双方将看不到对方的仅好友可见素材，好友列表也会同步移除。之后仍可通过对方主页重新申请加好友。`,
      '删除好友？',
      {
        confirmButtonText: '删除好友',
        cancelButtonText: '再想想',
        type: 'warning',
        confirmButtonClass: 'btn-danger',
        distinguishCancelAndClose: true,
        closeOnClickModal: false,
      },
    )
    return true
  } catch {
    return false
  }
}
