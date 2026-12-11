// 接收后台的用户查询与启停请求。
// 账户状态规则和审计由 AdminUserService 统一处理。
package com.aievent.aggregation.controller;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.service.AdminUserService;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
@RestController @RequestMapping("/api/admin/users")
public class AdminUserController {
    private final AdminUserService users;
    public AdminUserController(AdminUserService users){this.users=users;}
    @GetMapping public PageResult<UserResponse> list(@RequestParam(required=false) String email,@RequestParam(required=false) Boolean enabled,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return users.list(email,enabled,page,size);}
    @PatchMapping("/{id}") public UserResponse change(Principal principal,@PathVariable Long id,@RequestBody EnabledRequest request){return users.setEnabled(principal.getName(),id,request.enabled());}
}
