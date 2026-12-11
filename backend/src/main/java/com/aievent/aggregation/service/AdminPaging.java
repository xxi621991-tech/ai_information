// 统一检查后台页码、每页条数和搜索词长度，让不同列表遵循同一边界。
package com.aievent.aggregation.service;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
public final class AdminPaging {
    private AdminPaging() {}
    public static Pageable page(int page,int size){
        if(page<0||size<1||size>100||(long)page*size>Integer.MAX_VALUE)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"page必须非负，size必须在1至100之间");
        return PageRequest.of(page,size,Sort.by(Sort.Direction.DESC,"id"));
    }
    public static String query(String value,int max){
        if(value==null)return "";
        String text=value.strip();
        if(text.length()>max)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"查询条件过长");
        return text;
    }
}
