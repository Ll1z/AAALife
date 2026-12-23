package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.PageResult;
import com.aaalife.dto.admin.AdminFriendApplyQuery;
import com.aaalife.dto.admin.AdminFriendApplyVO;
import com.aaalife.dto.admin.AdminFriendVO;
import com.aaalife.dto.admin.AdminMediaQuery;
import com.aaalife.dto.admin.AdminMediaVO;
import com.aaalife.dto.admin.AdminOverviewVO;
import com.aaalife.dto.admin.AdminPageQuery;
import com.aaalife.dto.admin.AdminProfileVO;
import com.aaalife.dto.admin.AdminSystemVO;
import com.aaalife.dto.admin.AdminUserVO;
import com.aaalife.security.AdminApi;
import com.aaalife.security.AuthContext;
import com.aaalife.security.LoginUser;
import com.aaalife.service.AdminAuthService;
import com.aaalife.service.AdminService;
import com.aaalife.service.MediaService;
import com.aaalife.service.MediaStreamWriter;
import com.aaalife.service.SystemMonitorService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第 3 期管理员后台只读数据接口（/api/admin，docs/13 §2.4、§3）。
 *
 * <p>全部 @AdminApi：游客 40100；普通用户 Token 40300；管理员 Token（Bearer 或 admin_access_token Cookie）
 * 且 DB 角色为 ADMIN 才可访问。只提供 GET；不存在任何管理员写/删/上传接口。
 * 所有响应 Cache-Control: no-store（含 stream/download，复用 MediaStreamWriter 的 no-store 重载）。</p>
 */
@AdminApi
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AdminAuthService adminAuthService;
    private final AdminService adminService;
    private final MediaService mediaService;
    private final MediaStreamWriter mediaStreamWriter;
    private final SystemMonitorService systemMonitorService;

    /** 当前管理员资料（AdminProfileVO）。 */
    @GetMapping("/me")
    public ApiResponse<AdminProfileVO> me(HttpServletRequest request) {
        return ApiResponse.ok(adminAuthService.me(AuthContext.requireUser(request)));
    }

    /** 总览（docs/13 §3.1）。 */
    @GetMapping("/overview")
    public ApiResponse<AdminOverviewVO> overview() {
        return ApiResponse.ok(adminService.getOverview());
    }

    /**
     * 第 4 期：服务器资源 + 存储/流量告警（只读；@AdminApi 由类注解保证；no-store）。
     * 不返回磁盘路径/环境变量/密钥；无 traffic.json 时 traffic.available=false 仍 200。
     */
    @GetMapping("/system")
    public ApiResponse<AdminSystemVO> system(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ApiResponse.ok(systemMonitorService.getSystem());
    }

    /** 用户总览（含管理员自己；按 created_at DESC, id DESC；keyword 匹配 username/nickname/email）。 */
    @GetMapping("/users")
    public ApiResponse<PageResult<AdminUserVO>> users(@Valid @ModelAttribute AdminPageQuery query) {
        return ApiResponse.ok(adminService.listUsers(query));
    }

    /** 全部素材/上传记录（全部用户、全部可见性含 PRIVATE；docs/13 §3.3）。 */
    @GetMapping("/media")
    public ApiResponse<PageResult<AdminMediaVO>> media(@Valid @ModelAttribute AdminMediaQuery query) {
        return ApiResponse.ok(adminService.listMedia(query));
    }

    /** 单条素材详情；不存在 40402；非法 id 40001。 */
    @GetMapping("/media/{id}")
    public ApiResponse<AdminMediaVO> mediaDetail(@PathVariable Long id) {
        return ApiResponse.ok(adminService.getMedia(id));
    }

    /**
     * 管理员预览任意可见性素材（含 PRIVATE）：Cookie-only 亦可（img/video 原生请求）。
     * 复用 MediaService.openContent（管理员 bypass 在 MediaPermissionService）与 MediaStreamWriter 的 Range 逻辑；
     * 仅 Cache-Control 覆盖为 no-store。不存在 40402；磁盘缺 40404；Range 206/416。
     */
    @GetMapping("/media/{id}/stream")
    public void stream(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        LoginUser admin = AuthContext.requireUser(request);
        // 第 4b 期：管理员 stream 同样走默认播放流（有 playback_key 用 720p，否则 main）；download 仍 main
        MediaService.MediaContent content = mediaService.openPlaybackContent(admin, id);
        mediaStreamWriter.writeStream(request, response, content, "no-store");
    }

    /** 管理员下载任意可见性素材：原始文件名安全头与第 1 期一致；Cache-Control: no-store。 */
    @GetMapping("/media/{id}/download")
    public void download(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        LoginUser admin = AuthContext.requireUser(request);
        MediaService.MediaContent content = mediaService.openContent(admin, id);
        mediaStreamWriter.writeDownload(response, content, "no-store");
    }

    /**
     * 第 4b 期：管理员查看任意素材封面（no-store；无封面 40404；非 READY 仍 40930/40931；不存在 40402）。
     * 复用 MediaService.openCover（@AdminApi 由类注解保证 + assertCanView 管理员 bypass）。
     */
    @GetMapping("/media/{id}/cover")
    public void cover(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        LoginUser admin = AuthContext.requireUser(request);
        MediaService.CoverContent cover = mediaService.openCover(admin, id);
        mediaStreamWriter.writeCover(response, cover, "no-store");
    }

    /** 全部好友关系（每对仅 user_id &lt; friend_id 的一行；userA.id &lt; userB.id；docs/13 §3.4）。 */
    @GetMapping("/friends")
    public ApiResponse<PageResult<AdminFriendVO>> friends(@Valid @ModelAttribute AdminPageQuery query) {
        return ApiResponse.ok(adminService.listFriends(query));
    }

    /** 好友申请记录（全部历史状态；status 可选过滤；docs/13 §3.5）。 */
    @GetMapping("/friend-applies")
    public ApiResponse<PageResult<AdminFriendApplyVO>> friendApplies(
            @Valid @ModelAttribute AdminFriendApplyQuery query) {
        return ApiResponse.ok(adminService.listFriendApplies(query));
    }
}
