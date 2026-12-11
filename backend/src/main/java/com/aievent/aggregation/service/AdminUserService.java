// 负责管理员查询和启停账号。
// 涉及管理员状态的写入要防止并发停用造成后台无人可用。
package com.aievent.aggregation.service;
import com.aievent.aggregation.dto.AdminDtos.*;
import com.aievent.aggregation.entity.User;
import com.aievent.aggregation.repository.UserRepository;
import jakarta.persistence.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
@Service
public class AdminUserService {
    private final UserRepository users;private final AdminAuditService audit;private final EntityManager em;
    public AdminUserService(UserRepository users,AdminAuditService audit,EntityManager em){this.users=users;this.audit=audit;this.em=em;}
    @Transactional(readOnly=true)
    public PageResult<UserResponse> list(String email,Boolean enabled,int page,int size){var found=users.search(AdminPaging.query(email,160),enabled,AdminPaging.page(page,size));return new PageResult<>(found.map(UserResponse::from).getContent(),found.getTotalElements(),page,size);}
    @Transactional
    public UserResponse setEnabled(String actorEmail,Long id,Boolean enabled){
        if(enabled==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"enabled必填");
        // Lock the entire admin set before rereading the actor; concurrent mutual disabling cannot remove every operator.
        // 先锁住管理员相关记录，再检查操作者及目标账号，避免两人并发停用导致管理后台无人可用。
        var administrators=users.lockAdministrators(User.Role.ADMIN);
        User actor=users.findByEmailIgnoreCase(actorEmail).orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"请先登录"));
        em.refresh(actor);
        if(!actor.isEnabled()||actor.getRole()!=User.Role.ADMIN)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"当前账号没有管理权限");
        User target=em.find(User.class,id,LockModeType.PESSIMISTIC_WRITE);
        if(target==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"用户不存在");
        if(!enabled&&target.getId().equals(actor.getId()))throw new ResponseStatusException(HttpStatus.CONFLICT,"不能停用自己的账号");
        if(!enabled&&target.getRole()==User.Role.ADMIN&&target.isEnabled()&&administrators.stream().filter(User::isEnabled).count()<=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"必须保留至少一个启用的管理员");
        if(target.isEnabled()!=enabled){target.setEnabled(enabled);users.save(target);audit.record(actor,"USER_STATUS","user",String.valueOf(id),"enabled="+enabled);}
        return UserResponse.from(target);
    }
}
