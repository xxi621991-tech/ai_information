// 负责注册、密码验证和签发登录响应。
// 控制器处理 HTTP，这里处理账号规则。
package com.aievent.aggregation.service;

import com.aievent.aggregation.config.JwtService;
import com.aievent.aggregation.dto.AuthDtos;
import com.aievent.aggregation.entity.User;
import com.aievent.aggregation.repository.UserRepository;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService, AuthenticationManager authenticationManager) {
        this.users = users; this.passwordEncoder = passwordEncoder; this.jwtService = jwtService; this.authenticationManager = authenticationManager;
    }

    // 注册时检查邮箱是否已经存在，保存密码哈希，并返回可供前端建立会话的数据。
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest request) {
        String email = request.email().trim().toLowerCase(java.util.Locale.ROOT);
        if (users.existsByEmailIgnoreCase(email)) throw new IllegalArgumentException("邮箱已注册");
        User user = new User(); user.setEmail(email); user.setPassword(passwordEncoder.encode(request.password())); user.setRole(User.Role.USER);
        User saved = users.save(user);
        return response(saved);
    }

    // 由认证管理器校验邮箱、密码和账户状态，成功后读取该账户并生成令牌。
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest request) {
        String email = request.email().trim().toLowerCase(java.util.Locale.ROOT);
        try { authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(email, request.password())); }
        catch(org.springframework.security.authentication.DisabledException ex){throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED,"账号已停用");}
        return response(users.findByEmailIgnoreCase(email).orElseThrow());
    }

    public com.aievent.aggregation.dto.AdminDtos.UserResponse me(String email){
        User user=users.findByEmailIgnoreCase(email).orElseThrow(()->new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED,"请先登录"));
        if(!user.isEnabled())throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED,"账号已停用");
        return com.aievent.aggregation.dto.AdminDtos.UserResponse.from(user);
    }
    private AuthDtos.AuthResponse response(User user) {
        return new AuthDtos.AuthResponse(jwtService.generateToken(user), "Bearer", user.getId(), user.getEmail(), user.getRole().name());
    }
}
