package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.MultipartUtils;
import com.aaalife.common.PageResult;
import com.aaalife.dto.media.MediaListQuery;
import com.aaalife.dto.media.MediaVO;
import com.aaalife.dto.user.UpdateProfileRequest;
import com.aaalife.dto.user.UserPrivateVO;
import com.aaalife.dto.user.UserPublicVO;
import com.aaalife.security.AuthContext;
import com.aaalife.security.LoginUser;
import com.aaalife.security.PublicApi;
import com.aaalife.security.UserApi;
import com.aaalife.service.MediaService;
import com.aaalife.service.MediaStreamWriter;
import com.aaalife.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 用户与公开主页接口（/api/users）。
 * 注意：静态 /me 路由优先于 /{username}；保留词机制防止注册 "me"/管理员用户名。
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final MediaService mediaService;
    private final MediaStreamWriter mediaStreamWriter;

    @UserApi
    @GetMapping("/me")
    public ApiResponse<UserPrivateVO> me(HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(userService.getPrivate(current));
    }

    @UserApi
    @PatchMapping("/me")
    public ApiResponse<UserPrivateVO> updateMe(@Valid @RequestBody UpdateProfileRequest body,
                                               HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(userService.updateProfile(current, body));
    }

    @UserApi
    @PostMapping(value = "/me/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<UserPrivateVO> uploadAvatar(@RequestParam("file") MultipartFile file,
                                                   HttpServletRequest request) {
        MultipartUtils.requireSingleFilePart(request, "file");
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(userService.uploadAvatar(current, file));
    }

    @PublicApi
    @GetMapping("/{username}")
    public ApiResponse<UserPublicVO> profile(@PathVariable String username, HttpServletRequest request) {
        return ApiResponse.ok(userService.getPublicProfile(AuthContext.getCurrentUser(request), username));
    }

    @PublicApi
    @GetMapping("/{username}/media")
    public ApiResponse<PageResult<MediaVO>> mediaList(@PathVariable String username,
                                                      @Valid @ModelAttribute MediaListQuery query,
                                                      HttpServletRequest request) {
        return ApiResponse.ok(mediaService.listUserMedia(AuthContext.getCurrentUser(request), username, query));
    }

    @PublicApi
    @GetMapping("/{username}/avatar")
    public void avatar(@PathVariable String username, HttpServletResponse response) {
        UserService.AvatarFile avatar = userService.getAvatar(username);
        mediaStreamWriter.writeAvatar(response, avatar);
    }
}
