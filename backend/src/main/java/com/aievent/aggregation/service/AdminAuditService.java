// 统一写入和查询管理员操作日志。
// 业务服务交入操作对象和简要说明，便于日后核对。
package com.aievent.aggregation.service;
import com.aievent.aggregation.entity.*;
import com.aievent.aggregation.repository.*;
import com.aievent.aggregation.dto.AdminDtos.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.core.context.SecurityContextHolder;
@Service
public class AdminAuditService {
    private final AdminAuditRepository audit;
    public AdminAuditService(AdminAuditRepository audit){this.audit=audit;}
    @Transactional
    public void record(User actor,String action,String targetType,String targetId,String detail){
        String email=actor==null?currentName():actor.getEmail();
        audit.save(new AdminAuditLog(actor==null?null:actor.getId(),email,action,targetType,targetId,detail));
    }
    private String currentName(){var auth=SecurityContextHolder.getContext().getAuthentication();return auth==null?"system":auth.getName();}
    @Transactional(readOnly=true)
    public PageResult<AuditResponse> list(String action,int page,int size){var found=audit.search(AdminPaging.query(action,64),AdminPaging.page(page,size));return new PageResult<>(found.map(AuditResponse::from).getContent(),found.getTotalElements(),page,size);}
}
