// 接收注册、登录和查询当前账户的请求，再把账号与令牌处理交给业务服务。
package com.aievent.aggregation.controller;

import com.aievent.aggregation.dto.AuthDtos;
import com.aievent.aggregation.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    public AuthController(AuthService authService) { this.authService = authService; }

    @org.springframework.web.bind.annotation.GetMapping("/me")
    public com.aievent.aggregation.dto.AdminDtos.UserResponse me(java.security.Principal principal){return authService.me(principal.getName());}

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthDtos.AuthResponse register(@Valid @RequestBody AuthDtos.RegisterRequest request) { return authService.register(request); }

    @PostMapping("/login")
    public AuthDtos.AuthResponse login(@Valid @RequestBody AuthDtos.LoginRequest request) { return authService.login(request); }
}
