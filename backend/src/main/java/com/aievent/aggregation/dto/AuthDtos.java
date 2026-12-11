// 定义注册、登录请求和登录成功响应。
// 响应把令牌和页面所需的用户信息一起交回前端。
package com.aievent.aggregation.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AuthDtos {
    private AuthDtos() {}
    public record RegisterRequest(@NotBlank @Email @Size(max=160) String email, @NotBlank @Size(min = 8, max = 72) String password) {}
    public record LoginRequest(@NotBlank @Email @Size(max=160) String email, @NotBlank String password) {}
    public record AuthResponse(String token, String tokenType, Long userId, String email, String role) {}
    public record MessageResponse(String message) {}
}
