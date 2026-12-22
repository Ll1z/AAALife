package com.aaalife.permission;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.domain.Media;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.Role;
import com.aaalife.security.LoginUser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 期逻辑单测：处理状态对列表/详情/stream/download 的访问规则与错误码（40930/40931/40402）。
 */
class MediaProcessAccessPolicyTest {

    private static final LoginUser OWNER = new LoginUser(10L, "alice", Role.USER);
    private static final LoginUser OTHER = new LoginUser(11L, "bob", Role.USER);
    private static final LoginUser ADMIN = new LoginUser(1L, "admin", Role.ADMIN);

    private static Media media(long ownerId, ProcessStatus status) {
        Media media = new Media();
        media.setId(100L);
        media.setUserId(ownerId);
        media.setProcessStatus(status);
        return media;
    }

    private static void assertCode(int expectedCode, String expectedMessage, Runnable action) {
        BusinessException ex = assertThrows(BusinessException.class, action::run);
        assertEquals(expectedCode, ex.getErrorCode().getCode());
        assertEquals(expectedMessage, ex.getMessage());
        assertEquals(expectedCode == 40402 ? 404 : 409, ex.getErrorCode().getHttpStatus());
    }

    @Test
    void ready_isReadableByEveryone() {
        Media ready = media(10L, ProcessStatus.READY);
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(OWNER, ready));
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(OTHER, ready));
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(ADMIN, ready));
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(null, ready));
    }

    @Test
    void pendingOwnerAndAdmin_get40930_withExactMessage() {
        Media pending = media(10L, ProcessStatus.PENDING);
        assertCode(40930, "素材正在处理中，请稍后再试",
                () -> MediaProcessAccessPolicy.assertReadable(OWNER, pending));
        assertCode(40930, "素材正在处理中，请稍后再试",
                () -> MediaProcessAccessPolicy.assertReadable(ADMIN, pending));
    }

    @Test
    void processingOwnerAndAdmin_get40930() {
        Media processing = media(10L, ProcessStatus.PROCESSING);
        assertCode(40930, "素材正在处理中，请稍后再试",
                () -> MediaProcessAccessPolicy.assertReadable(OWNER, processing));
        assertCode(40930, "素材正在处理中，请稍后再试",
                () -> MediaProcessAccessPolicy.assertReadable(ADMIN, processing));
    }

    @Test
    void failedOwnerAndAdmin_get40931_withExactMessage() {
        Media failed = media(10L, ProcessStatus.FAILED);
        assertCode(40931, "素材处理失败，请删除后重新上传",
                () -> MediaProcessAccessPolicy.assertReadable(OWNER, failed));
        assertCode(40931, "素材处理失败，请删除后重新上传",
                () -> MediaProcessAccessPolicy.assertReadable(ADMIN, failed));
    }

    @Test
    void nonOwner_nonReady_always40402_hidesPendingOrFailedExistence() {
        for (ProcessStatus status : new ProcessStatus[]{ProcessStatus.PENDING, ProcessStatus.PROCESSING,
                ProcessStatus.FAILED}) {
            Media media = media(10L, status);
            assertCode(40402, "素材不存在", () -> MediaProcessAccessPolicy.assertReadable(OTHER, media));
            assertCode(40402, "素材不存在", () -> MediaProcessAccessPolicy.assertReadable(null, media));
        }
    }

    @Test
    void nullStatus_isTreatedAsReady_forLegacyRows() {
        Media legacy = media(10L, null);
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(null, legacy));
        assertDoesNotThrow(() -> MediaProcessAccessPolicy.assertReadable(OWNER, legacy));
    }

    @Test
    void listFilter_onlyOwnerGetsAllStatuses() {
        assertFalse(MediaProcessAccessPolicy.shouldRestrictListToReady(OWNER, 10L));
        assertTrue(MediaProcessAccessPolicy.shouldRestrictListToReady(OTHER, 10L));
        assertTrue(MediaProcessAccessPolicy.shouldRestrictListToReady(null, 10L));
        // 管理员素材 API 另走管理员查询，不过滤；公共用户列表对非 owner 仍只显示 READY
        assertTrue(MediaProcessAccessPolicy.shouldRestrictListToReady(ADMIN, 10L));
    }

    @Test
    void errorCodes_contractValues() {
        assertEquals(40930, ErrorCode.MEDIA_PROCESSING.getCode());
        assertEquals(409, ErrorCode.MEDIA_PROCESSING.getHttpStatus());
        assertEquals("素材正在处理中，请稍后再试", ErrorCode.MEDIA_PROCESSING.getDefaultMessage());
        assertEquals(40931, ErrorCode.MEDIA_PROCESS_FAILED.getCode());
        assertEquals(409, ErrorCode.MEDIA_PROCESS_FAILED.getHttpStatus());
        assertEquals("素材处理失败，请删除后重新上传", ErrorCode.MEDIA_PROCESS_FAILED.getDefaultMessage());
        assertEquals(4, ProcessStatus.values().length);
    }
}
