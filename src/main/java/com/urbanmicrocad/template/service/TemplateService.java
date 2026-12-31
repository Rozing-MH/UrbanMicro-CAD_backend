package com.urbanmicrocad.template.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import com.urbanmicrocad.common.security.CurrentUser;
import com.urbanmicrocad.template.converter.TemplateConverter;
import com.urbanmicrocad.template.dto.SaveCustomTemplateRequest;
import com.urbanmicrocad.template.dto.TemplateDTO;
import com.urbanmicrocad.template.entity.ProjectTemplate;
import com.urbanmicrocad.template.mapper.TemplateMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class TemplateService implements ITemplateService {
    private static final String ROAD_SECTION_CATEGORY = "ROAD_SECTION";
    private static final String CUSTOM_CATEGORY = "CUSTOM";
    private static final Set<String> VALID_CATEGORIES = Set.of(
        "BASIC_INTERSECTION",
        "CLOVERLEAF",
        "TURBINE",
        "DIAMOND",
        "ROUNDABOUT",
        "BRIDGE_INTERCHANGE",
        "VIADUCT",
        "CUSTOM"
    );

    private final TemplateMapper templateMapper;
    private final ObjectMapper objectMapper;
    private final TemplateConverter templateConverter;

    public TemplateService(TemplateMapper templateMapper, TemplateConverter templateConverter) {
        this.templateMapper = templateMapper;
        this.objectMapper = new ObjectMapper();
        this.templateConverter = templateConverter;
    }

    @Override
    public List<TemplateDTO> list(String category, CurrentUser user) {
        if (ROAD_SECTION_CATEGORY.equals(category)) {
            return listCrossSectionTemplates();
        }
        if ("SYSTEM_CONFIG".equals(category)) {
            return templateMapper.selectList(activeTemplateQuery()
                    .isNull(ProjectTemplate::getUserId)
                    .apply("category = 'SYSTEM_CONFIG'"))
                .stream().map(templateConverter::toDto).toList();
        }
        if (category != null && !category.isBlank() && !VALID_CATEGORIES.contains(category)) {
            return List.of();
        }
        // 未指定分类时维持原样例列表契约，断面由专门的分类查询返回。
        LambdaQueryWrapper<ProjectTemplate> query = activeTemplateQuery()
            .apply("category NOT IN ('ROAD_SECTION','SYSTEM_CONFIG')");
        if (category != null && !category.isBlank()) {
            // Wrapper 条件不会沿用实体上的枚举处理器，PostgreSQL 不能直接比较 enum 和 varchar。
            query.apply("category = {0,typeHandler=com.urbanmicrocad.common.config.PgEnumTypeHandler}", category);
        }
        // 包含系统模板 (userId IS NULL) + 当前用户自定义模板
        if (user != null) {
            query.and(w -> w.isNull(ProjectTemplate::getUserId)
                .or(sub -> sub.eq(ProjectTemplate::getUserId, user.id())));
        } else {
            query.isNull(ProjectTemplate::getUserId);
        }
        return templateMapper.selectList(query).stream()
            .map(templateConverter::toDto)
            .map(this::summary)
            .toList();
    }

    // Lists carry only catalog metadata. Full variants are returned by the UUID detail endpoint.
    private TemplateDTO summary(TemplateDTO dto) {
        if (!(dto.snapshotData() instanceof ObjectNode data) || !data.has("variants")) {
            return dto;
        }
        ObjectNode metadata = objectMapper.createObjectNode();
        for (String field : List.of("key", "counts", "detail", "roads", "viewBox", "river")) {
            if (data.has(field)) metadata.set(field, data.get(field));
        }
        return new TemplateDTO(dto.id(), dto.name(), dto.category(), metadata, dto.thumbnailUrl(), null);
    }

    @Override
    public TemplateDTO get(UUID id, CurrentUser user) {
        LambdaQueryWrapper<ProjectTemplate> query = activeTemplateQuery().eq(ProjectTemplate::getId, id);
        if (user != null) {
            query.and(w -> w.isNull(ProjectTemplate::getUserId)
                .or(sub -> sub.eq(ProjectTemplate::getUserId, user.id())));
        } else {
            query.isNull(ProjectTemplate::getUserId);
        }
        ProjectTemplate template = templateMapper.selectOne(query);
        if (template == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "模板不存在");
        }
        return templateConverter.toDto(template);
    }

    /**
     * 保存用户自定义断面模板。category 强制设为 CUSTOM。
     */
    @Override
    public TemplateDTO saveCustomTemplate(CurrentUser user, SaveCustomTemplateRequest request) {
        validateProfile(request.profile());
        checkDuplicateName(user.id(), request.name());
        OffsetDateTime now = OffsetDateTime.now();
        ProjectTemplate template = new ProjectTemplate();
        template.setId(UUID.randomUUID());
        template.setName(request.name());
        template.setCategory(CUSTOM_CATEGORY);
        template.setSnapshotData(snapshotDataFromProfile(request.profile()));
        template.setThumbnailUrl("");
        template.setUserId(user.id());
        template.setCreatedAt(now);
        template.setUpdatedAt(now);
        template.setIsDeleted(false);
        templateMapper.insert(template);
        return templateConverter.toCustomDto(template, request.profile(), CUSTOM_CATEGORY);
    }

    private void validateProfile(JsonNode profile) {
        if (profile == null || !profile.isObject()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "profile 必须为有效 JSON 对象");
        }
        if (!profile.has("lanes") || !profile.get("lanes").isArray()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "profile 必须包含 lanes 数组");
        }
    }

    private void checkDuplicateName(Long userId, String name) {
        boolean exists = templateMapper.selectCount(new LambdaQueryWrapper<ProjectTemplate>()
            .eq(ProjectTemplate::getUserId, userId)
            .eq(ProjectTemplate::getName, name)
            .eq(ProjectTemplate::getIsDeleted, false)) > 0;
        if (exists) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "已存在同名自定义模板");
        }
    }

    /**
     * 软删除用户自定义模板。仅模板所有者可删除，系统模板不可删除。
     */
    @Override
    @Transactional
    public void deleteCustomTemplate(CurrentUser user, UUID id) {
        ProjectTemplate template = templateMapper.selectOne(new LambdaQueryWrapper<ProjectTemplate>()
            .eq(ProjectTemplate::getId, id)
            .eq(ProjectTemplate::getIsDeleted, false));
        if (template == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "模板不存在");
        }
        if (template.getUserId() == null) {
            throw new ApiException(ErrorCode.FORBIDDEN, "系统模板不可删除");
        }
        if (!template.getUserId().equals(user.id())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "只能删除自己创建的模板");
        }
        template.setIsDeleted(true);
        template.setUpdatedAt(OffsetDateTime.now());
        templateMapper.updateById(template);
    }

    private JsonNode snapshotDataFromProfile(JsonNode profile) {
        ObjectNode snapshotData = objectMapper.createObjectNode();
        snapshotData.set("profile", profile.deepCopy());
        return snapshotData;
    }

    @Override
    public List<TemplateDTO> listCrossSectionTemplates() {
        return templateMapper.selectList(new LambdaQueryWrapper<ProjectTemplate>()
                .eq(ProjectTemplate::getIsDeleted, false)
                .isNull(ProjectTemplate::getUserId)
                .apply("category = 'ROAD_SECTION'")
                .orderByAsc(ProjectTemplate::getId))
            .stream().map(templateConverter::toDto).toList();
    }

    @Override
    public List<JsonNode> listCrossSections() {
        return listCrossSectionTemplates().stream()
            .map(TemplateDTO::profile)
            .toList();
    }

    @Override
    public JsonNode getCrossSection(String id) {
        return listCrossSectionTemplates().stream()
            .map(TemplateDTO::profile)
            .filter(p -> p != null && id.equals(p.path("id").asText()))
            .findFirst()
            .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "断面模板不存在"));
    }

    private LambdaQueryWrapper<ProjectTemplate> activeTemplateQuery() {
        return new LambdaQueryWrapper<ProjectTemplate>()
            .eq(ProjectTemplate::getIsDeleted, false)
            .orderByDesc(ProjectTemplate::getUpdatedAt);
    }
}
