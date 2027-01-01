package com.urbanmicrocad.project.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.config.JsonNodeTypeHandler;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import com.urbanmicrocad.common.security.CurrentUser;
import com.urbanmicrocad.common.response.PageResponse;
import com.urbanmicrocad.project.converter.ProjectConverter;
import com.urbanmicrocad.project.dto.CreateProjectRequest;
import com.urbanmicrocad.project.dto.ProjectDTO;
import com.urbanmicrocad.project.dto.ProjectSnapshotDTO;
import com.urbanmicrocad.project.dto.ProjectSummaryDTO;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;
import com.urbanmicrocad.project.dto.SaveAsRequest;
import org.springframework.dao.DuplicateKeyException;
import com.urbanmicrocad.project.dto.UpdateProjectRequest;
import com.urbanmicrocad.project.entity.Project;
import com.urbanmicrocad.project.entity.ProjectSnapshot;
import com.urbanmicrocad.project.mapper.ProjectMapper;
import com.urbanmicrocad.project.mapper.ProjectSnapshotMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.UUID;

@Service
public class ProjectService implements IProjectService {
    private static final int MAX_LIST_SIZE = 100;

    private final ProjectMapper projectMapper;
    private final ProjectSnapshotMapper snapshotMapper;
    private final ObjectMapper objectMapper;
    private final ProjectConverter projectConverter;

    public ProjectService(ProjectMapper projectMapper, ProjectSnapshotMapper snapshotMapper,
                          ObjectMapper objectMapper, ProjectConverter projectConverter) {
        this.projectMapper = projectMapper;
        this.snapshotMapper = snapshotMapper;
        this.objectMapper = objectMapper;
        this.projectConverter = projectConverter;
    }

    @Override
    public PageResponse<ProjectSummaryDTO> list(CurrentUser user, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.clamp(size, 1, MAX_LIST_SIZE);
        Page<Project> mpPage = projectMapper.selectPage(new Page<>(safePage, safeSize), ownerQuery(user.id()));
        return PageResponse.from(mpPage, projectConverter::toSummaryDto);
    }

    @Override
    @Transactional
    public ProjectDTO create(CurrentUser user, CreateProjectRequest request) {
        OffsetDateTime now = OffsetDateTime.now();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        project.setUserId(user.id());
        project.setName(request.name().strip());
        project.setDescription(defaultString(request.description()));
        project.setTopologyData(JsonNodeTypeHandler.emptyObject());
        project.setRuleData(defaultRuleData());
        project.setVersion(1);
        project.setCreatedAt(now);
        project.setUpdatedAt(now);
        project.setIsDeleted(false);
        try {
            projectMapper.insert(project);
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
        return projectConverter.toDto(project);
    }

    @Override
    public ProjectDTO get(CurrentUser user, UUID id) {
        return projectConverter.toDto(requireProject(user, id));
    }

    @Override
    @Transactional
    public ProjectDTO update(CurrentUser user, UUID id, UpdateProjectRequest request) {
        Project project = requireProjectForUpdate(user, id);
        project.setName(request.name().strip());
        project.setDescription(defaultString(request.description()));
        project.setUpdatedAt(OffsetDateTime.now());
        try {
            projectMapper.updateById(project);
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
        return projectConverter.toDto(project);
    }

    @Override
    @Transactional
    public void delete(CurrentUser user, UUID id) {
        Project project = requireProjectForUpdate(user, id);
        project.setIsDeleted(true);
        project.setUpdatedAt(OffsetDateTime.now());
        projectMapper.updateById(project);
    }

    /**
     * 保存工程快照。
     * 并发安全：使用 SELECT ... FOR UPDATE 行锁防止并发保存冲突。
     * 每次保存都分配独立版本，包括数据未变而不会触发版本触发器的情况。
     */
    @Override
    @Transactional
    public ProjectDTO saveSnapshot(CurrentUser user, UUID id, SaveSnapshotRequest request) {
        SnapshotValidator.validate(request);
        Project project = requireProjectForUpdate(user, id);
        checkBaseVersion(project, request.baseVersion());
        return persistSnapshot(user, project, request);
    }

    private static void checkBaseVersion(Project project, Integer baseVersion) {
        if (baseVersion == null || baseVersion < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "缺少有效的 baseVersion，请先另存或导出草稿，再重新打开工程");
        }
        if (!baseVersion.equals(project.getVersion())) {
            throw new ApiException(ErrorCode.CONFLICT, "工程已更新到 v" + project.getVersion()
                + "，无法覆盖。请先另存或导出草稿，再重新打开工程");
        }
    }

    /** 新工程和首条历史共用外层事务，不复制源工程的版本链。 */
    @Override
    @Transactional
    public ProjectDTO saveAs(CurrentUser user, UUID id, SaveAsRequest request) {
        SnapshotValidator.validate(request.snapshot());
        Project source = requireProjectForUpdate(user, id);
        ProjectDTO copy = create(user, new CreateProjectRequest(request.name(), source.getDescription()));
        return persistSnapshot(user, requireProjectForUpdate(user, copy.id()), request.snapshot());
    }

    private ProjectDTO persistSnapshot(CurrentUser user, Project project, SaveSnapshotRequest request) {
        UUID id = project.getId();
        OffsetDateTime now = OffsetDateTime.now();
        project.setTopologyData(request.topologyData());
        project.setRuleData(request.ruleData());
        // 旧客户端把工程描述放在快照说明中。未提交描述时保留工程原值。
        String description = request.projectDescription() != null ? request.projectDescription() : request.description();
        if (description != null) project.setDescription(description);
        project.setUpdatedAt(now);
        // 触发器同样赋值 OLD.version + 1，内容变化也只递增一次。
        project.setVersion(Math.incrementExact(project.getVersion()));
        projectMapper.updateById(project);

        // 以数据库实际保存的版本和更新时间为准。
        Project updatedProject = requireProject(user, id);

        ProjectSnapshot snapshot = new ProjectSnapshot();
        snapshot.setId(UUID.randomUUID());
        snapshot.setProjectId(updatedProject.getId());
        snapshot.setVersion(updatedProject.getVersion());
        snapshot.setSnapshotData(snapshotData(request, now, updatedProject.getDescription()));
        snapshot.setDescription(defaultString(request.description()));
        snapshot.setCreatedAt(now);
        snapshot.setUpdatedAt(now);
        snapshot.setIsDeleted(false);
        snapshotMapper.insert(snapshot);
        return projectConverter.toDto(updatedProject);
    }

    @Override
    public PageResponse<ProjectSnapshotDTO> listSnapshots(CurrentUser user, UUID projectId, int page, int size) {
        requireProject(user, projectId);
        int safePage = Math.max(page, 1);
        int safeSize = Math.clamp(size, 1, MAX_LIST_SIZE);
        Page<ProjectSnapshot> mpPage = snapshotMapper.selectPage(new Page<>(safePage, safeSize),
            new LambdaQueryWrapper<ProjectSnapshot>()
                .eq(ProjectSnapshot::getProjectId, projectId)
                .eq(ProjectSnapshot::getIsDeleted, false)
                .orderByDesc(ProjectSnapshot::getVersion));
        return PageResponse.from(mpPage, s -> projectConverter.toSnapshotDto(s, false));
    }

    /**
     * 回滚到指定快照。
     * 并发安全：使用 SELECT ... FOR UPDATE 行锁防止并发修改。
     * 版本递增：依赖数据库触发器自动递增，回滚后重新读取 version。
     */
    @Override
    @Transactional
    public ProjectDTO restoreSnapshot(CurrentUser user, UUID projectId, UUID snapshotId, Integer baseVersion) {
        Project project = requireProjectForUpdate(user, projectId);
        ProjectSnapshot snapshot = requireSnapshot(projectId, snapshotId);
        checkBaseVersion(project, baseVersion);
        ProjectDTO restored = toDtoFromSnapshot(project, snapshot);
        // 旧档允许只读加载，持久恢复与普通保存遵守相同的写入条件。
        SnapshotValidator.validate(new SaveSnapshotRequest(restored.topologyData(), restored.ruleData(), null));
        project.setTopologyData(restored.topologyData());
        project.setRuleData(restored.ruleData());
        project.setDescription(restored.description());
        project.setUpdatedAt(OffsetDateTime.now());
        // version 不手动修改，由数据库触发器自动递增
        projectMapper.updateById(project);

        // 重新读取以获取触发器递增后的 version 值
        return projectConverter.toDto(requireProject(user, projectId));
    }

    /**
     * 按版本号加载快照数据（只读，不修改工程当前状态）。
     * 对齐设计文档 GET /api/projects/{id}/snapshots/{version}。
     */
    @Override
    public ProjectDTO getSnapshotByVersion(CurrentUser user, UUID projectId, int version) {
        Project project = requireProject(user, projectId);
        ProjectSnapshot snapshot = snapshotMapper.selectOne(new LambdaQueryWrapper<ProjectSnapshot>()
            .eq(ProjectSnapshot::getProjectId, projectId)
            .eq(ProjectSnapshot::getVersion, version)
            .eq(ProjectSnapshot::getIsDeleted, false));
        if (snapshot == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "快照版本不存在");
        }
        return toDtoFromSnapshot(project, snapshot);
    }

    /**
     * 从快照 JSONB 重建 ProjectDTO。
     * 兼容 topologyData/ruleData 和 topology/rules 两种键名。
     */
    private ProjectDTO toDtoFromSnapshot(Project project, ProjectSnapshot snapshot) {
        JsonNode data = snapshot.getSnapshotData();
        if (data == null || !data.isObject()) throw new ApiException(ErrorCode.BAD_REQUEST, "快照数据不完整");
        JsonNode topology = data.has("topologyData") ? data.get("topologyData") : data.get("topology");
        JsonNode rules = data.has("ruleData") ? data.get("ruleData") : data.get("rules");
        if (topology == null || rules == null) throw new ApiException(ErrorCode.BAD_REQUEST, "快照数据不完整");
        String description = data.path("projectDescription").asText(defaultString(snapshot.getDescription()));
        SaveSnapshotRequest scene = SnapshotValidator.readHistory(topology, rules, description);
        return new ProjectDTO(project.getId(), project.getName(), description, scene.topologyData(), scene.ruleData(),
            snapshot.getVersion(), snapshot.getCreatedAt(), snapshot.getUpdatedAt(), project.getUserId().toString(), null);
    }

    @Override
    public Project requireProject(CurrentUser user, UUID id) {
        Project project = projectMapper.selectOne(ownerQuery(user.id()).eq(Project::getId, id));
        if (project == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "工程不存在");
        }
        return project;
    }

    /**
     * 查询工程并加行锁（SELECT ... FOR UPDATE），用于写操作事务内防止并发修改。
     * 必须在 @Transactional 事务内调用。
     */
    @Override
    public Project requireProjectForUpdate(CurrentUser user, UUID id) {
        Project project = projectMapper.selectOneForUpdate(id, user.id());
        if (project == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "工程不存在");
        }
        return project;
    }

    private ProjectSnapshot requireSnapshot(UUID projectId, UUID snapshotId) {
        ProjectSnapshot snapshot = snapshotMapper.selectOne(new LambdaQueryWrapper<ProjectSnapshot>()
            .eq(ProjectSnapshot::getProjectId, projectId)
            .eq(ProjectSnapshot::getId, snapshotId)
            .eq(ProjectSnapshot::getIsDeleted, false));
        if (snapshot == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "快照不存在");
        }
        return snapshot;
    }

    private LambdaQueryWrapper<Project> ownerQuery(Long userId) {
        return new LambdaQueryWrapper<Project>()
            .eq(Project::getUserId, userId)
            .eq(Project::getIsDeleted, false)
            .orderByDesc(Project::getUpdatedAt, Project::getId);
    }

    private ApiException nameConflict() {
        return new ApiException(ErrorCode.CONFLICT, "工程名称已被使用（含已删除工程），请换一个名称");
    }

    private JsonNode defaultRuleData() {
        ObjectNode ruleData = objectMapper.createObjectNode();
        ruleData.putArray("ruleSets");
        ObjectNode odConfig = ruleData.putObject("odConfig");
        odConfig.putArray("pairs");
        return ruleData;
    }

    private JsonNode snapshotData(SaveSnapshotRequest request, OffsetDateTime savedAt, String projectDescription) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        snapshot.set("topologyData", request.topologyData());
        snapshot.set("ruleData", request.ruleData());
        snapshot.put("description", defaultString(request.description()));
        snapshot.put("projectDescription", defaultString(projectDescription));
        snapshot.put("savedAt", savedAt.toString());
        return snapshot;
    }

    private String defaultString(String value) {
        return value == null ? "" : value;
    }
}
