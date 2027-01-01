package com.urbanmicrocad.template.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.urbanmicrocad.template.entity.ProjectTemplate;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TemplateMapper extends BaseMapper<ProjectTemplate> {
    // xmin 也覆盖未维护 updated_at 的 SQL 导入。只用于短期缓存失效，不是工程版本。
    @Select("""
        SELECT md5(coalesce(string_agg(id::text || ':' || xmin::text, ',' ORDER BY id), ''))
        FROM prj_template
        WHERE NOT is_deleted AND (user_id IS NULL OR user_id = #{userId})
        """)
    String catalogVersion(@Param("userId") Long userId);
}
