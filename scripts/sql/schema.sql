-- ============================================================
-- 3. 定义枚举类型
-- ============================================================
CREATE TYPE enum_user_role AS ENUM ('ADMIN', 'USER');

CREATE TYPE enum_template_category AS ENUM (
    'BASIC_INTERSECTION',
    'CLOVERLEAF',
    'TURBINE',
    'DIAMOND',
    'ROUNDABOUT',
    'ROAD_SECTION',
    'VIADUCT',
    'BRIDGE_INTERCHANGE',
    'SYSTEM_CONFIG',
    'CUSTOM'
);

CREATE TYPE enum_lane_direction AS ENUM ('FORWARD', 'BACKWARD', 'BOTH');
CREATE TYPE enum_median_type AS ENUM ('PAINTED', 'CONCRETE', 'GRASS', 'BARRIER', 'NONE');
CREATE TYPE enum_elevation_mode AS ENUM ('GROUND', 'BRIDGE', 'TUNNEL', 'ANARCHY');
CREATE TYPE enum_turn_direction AS ENUM ('LEFT', 'RIGHT', 'STRAIGHT', 'U_TURN');
CREATE TYPE enum_lane_marking_type AS ENUM ('SOLID_WHITE', 'DASHED_WHITE', 'SOLID_DOUBLE_YELLOW', 'DASHED_YELLOW', 'NONE');
CREATE TYPE enum_transition_curve_type AS ENUM ('LINEAR', 'PARABOLIC', 'CUBIC');

-- ============================================================
-- 4. 定义通用触发器函数
-- ============================================================
CREATE OR REPLACE FUNCTION tf_set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION tf_project_version_increment()
RETURNS TRIGGER AS $$
BEGIN
    NEW.version = OLD.version + 1;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- ============================================================
-- 5. 建表（按外键依赖顺序）
-- ============================================================

-- 5.1 sys_user — 用户鉴权与权限管理表
CREATE TABLE sys_user (
    id              BIGINT              PRIMARY KEY GENERATED ALWAYS AS IDENTITY,
    username        VARCHAR(50)         NOT NULL UNIQUE,
    password_hash   VARCHAR(255)        NOT NULL,
    role            enum_user_role      NOT NULL DEFAULT 'USER',
    created_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    is_deleted      BOOLEAN             NOT NULL DEFAULT FALSE,

    CONSTRAINT chk_user_username_length  CHECK (LENGTH(username) >= 3),
    CONSTRAINT chk_user_username_format  CHECK (username ~ '^[a-zA-Z0-9_]+$')
);

CREATE TRIGGER trg_user_updated_at
    BEFORE UPDATE ON sys_user
    FOR EACH ROW
EXECUTE FUNCTION tf_set_updated_at();

COMMENT ON TABLE  sys_user               IS '用户鉴权与权限管理表';
COMMENT ON COLUMN sys_user.id            IS '主键，自增';
COMMENT ON COLUMN sys_user.username      IS '用户名，唯一，3-50字符，仅字母数字下划线';
COMMENT ON COLUMN sys_user.password_hash IS 'BCrypt加密密码，强度10';
COMMENT ON COLUMN sys_user.role          IS '角色：ADMIN / USER';
COMMENT ON COLUMN sys_user.created_at    IS '创建时间';
COMMENT ON COLUMN sys_user.updated_at    IS '更新时间，触发器自动维护';
COMMENT ON COLUMN sys_user.is_deleted    IS '软删除标记';

-- 5.2 prj_project — 工程主表
CREATE TABLE prj_project (
    id              UUID                PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         BIGINT              NOT NULL REFERENCES sys_user(id) ON DELETE RESTRICT,
    name            VARCHAR(100)        NOT NULL,
    description     TEXT                DEFAULT '',
    bbox            GEOMETRY(POLYGON, 4326),
    topology_data   JSONB               NOT NULL DEFAULT '{}',
    rule_data       JSONB               NOT NULL DEFAULT '{}',
    version         INTEGER             NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    is_deleted      BOOLEAN             NOT NULL DEFAULT FALSE,

    CONSTRAINT chk_project_name_length     CHECK (LENGTH(name) >= 1),
    CONSTRAINT chk_project_version_positive CHECK (version >= 1)
);

CREATE INDEX idx_project_user_id ON prj_project(user_id);
CREATE INDEX idx_project_bbox ON prj_project USING GIST(bbox);
CREATE UNIQUE INDEX uk_project_user_name ON prj_project(user_id, name);
CREATE INDEX idx_project_topology_gin ON prj_project USING GIN(topology_data);
CREATE INDEX idx_project_rule_gin ON prj_project USING GIN(rule_data);

CREATE TRIGGER trg_project_updated_at
    BEFORE UPDATE ON prj_project
    FOR EACH ROW
EXECUTE FUNCTION tf_set_updated_at();

CREATE TRIGGER trg_project_version_increment
    BEFORE UPDATE ON prj_project
    FOR EACH ROW
    WHEN (NEW.topology_data IS DISTINCT FROM OLD.topology_data
       OR NEW.rule_data IS DISTINCT FROM OLD.rule_data)
EXECUTE FUNCTION tf_project_version_increment();

COMMENT ON TABLE  prj_project                IS '工程主表，核心拓扑与规则以JSONB存储';
COMMENT ON COLUMN prj_project.id             IS '主键，UUID自动生成';
COMMENT ON COLUMN prj_project.user_id        IS '所属用户ID，外键关联sys_user.id，RESTRICT删除';
COMMENT ON COLUMN prj_project.name           IS '工程名称，同一用户下唯一';
COMMENT ON COLUMN prj_project.description    IS '工程描述';
COMMENT ON COLUMN prj_project.bbox           IS 'PostGIS空间范围(POLYGON, SRID=4326)，用于空间查询';
COMMENT ON COLUMN prj_project.topology_data  IS '路网拓扑JSONB：节点、路段、半边、横断面';
COMMENT ON COLUMN prj_project.rule_data      IS '交规规则JSONB：车道连接器、信控、限速等';
COMMENT ON COLUMN prj_project.version        IS '当前版本号，拓扑/规则变更时触发器自增';
COMMENT ON COLUMN prj_project.created_at     IS '创建时间';
COMMENT ON COLUMN prj_project.updated_at     IS '更新时间，触发器自动维护';
COMMENT ON COLUMN prj_project.is_deleted     IS '软删除标记';

-- 5.3 prj_snapshot — 工程版本快照表
CREATE TABLE prj_snapshot (
    id              UUID                PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      UUID                NOT NULL REFERENCES prj_project(id) ON DELETE CASCADE,
    version         INTEGER             NOT NULL,
    snapshot_data   JSONB               NOT NULL,
    description     VARCHAR(200)        DEFAULT '',
    created_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ         NOT NULL DEFAULT NOW(),
    is_deleted      BOOLEAN             NOT NULL DEFAULT FALSE,

    CONSTRAINT chk_snapshot_version_positive CHECK (version >= 1),
    CONSTRAINT chk_snapshot_data_not_empty   CHECK (snapshot_data != '{}'::jsonb AND snapshot_data != 'null'::jsonb)
);

CREATE INDEX idx_snapshot_project_id ON prj_snapshot(project_id);
CREATE UNIQUE INDEX uk_snapshot_project_version ON prj_snapshot(project_id, version);

CREATE TRIGGER trg_snapshot_updated_at
    BEFORE UPDATE ON prj_snapshot
    FOR EACH ROW
EXECUTE FUNCTION tf_set_updated_at();

COMMENT ON TABLE  prj_snapshot                IS '工程版本快照，支持回滚';
COMMENT ON COLUMN prj_snapshot.id             IS '主键，UUID自动生成';
COMMENT ON COLUMN prj_snapshot.project_id     IS '所属工程ID，外键关联prj_project.id，CASCADE删除';
COMMENT ON COLUMN prj_snapshot.version        IS '版本号，同一工程内唯一';
COMMENT ON COLUMN prj_snapshot.snapshot_data  IS '完整工程快照JSONB，结构见SnapshotData接口';
COMMENT ON COLUMN prj_snapshot.description    IS '快照描述，如"修改信控后保存"';
COMMENT ON COLUMN prj_snapshot.created_at     IS '创建时间';
COMMENT ON COLUMN prj_snapshot.updated_at     IS '更新时间，触发器自动维护';
COMMENT ON COLUMN prj_snapshot.is_deleted     IS '快照软删除标记';

-- 5.4 prj_template — 典型枢纽样例库表
CREATE TABLE prj_template (
    id              UUID                    PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         BIGINT                  REFERENCES sys_user(id) ON DELETE RESTRICT,
    name            VARCHAR(100)            NOT NULL,
    category        enum_template_category  NOT NULL,
    snapshot_data   JSONB                   NOT NULL,
    thumbnail_url   VARCHAR(500)            DEFAULT '',
    created_at      TIMESTAMPTZ             NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ             NOT NULL DEFAULT NOW(),
    is_deleted      BOOLEAN                 NOT NULL DEFAULT FALSE,

    CONSTRAINT chk_template_name_length       CHECK (LENGTH(name) >= 1),
    CONSTRAINT chk_template_snapshot_not_empty CHECK (snapshot_data != '{}'::jsonb AND snapshot_data != 'null'::jsonb)
);

CREATE INDEX idx_template_category ON prj_template(category);
CREATE INDEX idx_template_name ON prj_template(name);

CREATE TRIGGER trg_template_updated_at
    BEFORE UPDATE ON prj_template
    FOR EACH ROW
EXECUTE FUNCTION tf_set_updated_at();

COMMENT ON TABLE  prj_template                IS '典型枢纽样例库';
COMMENT ON COLUMN prj_template.user_id        IS '模板所属用户，NULL 表示系统模板';
COMMENT ON COLUMN prj_template.id             IS '主键，UUID自动生成';
COMMENT ON COLUMN prj_template.name           IS '模板名称，如"标准十字路口"';
COMMENT ON COLUMN prj_template.category       IS '分类枚举：BASIC_INTERSECTION/CLOVERLEAF/TURBINE/DIAMOND/ROUNDABOUT/CUSTOM';
COMMENT ON COLUMN prj_template.snapshot_data  IS '模板快照JSONB，结构与prj_snapshot.snapshot_data一致';
COMMENT ON COLUMN prj_template.thumbnail_url  IS '缩略图URL';
COMMENT ON COLUMN prj_template.created_at     IS '创建时间';
COMMENT ON COLUMN prj_template.updated_at     IS '更新时间，触发器自动维护';
COMMENT ON COLUMN prj_template.is_deleted     IS '软删除标记';

-- 5.5 rpt_evaluation_report — 交通评估报告表
CREATE TABLE rpt_evaluation_report (
    id                  UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id          UUID            NOT NULL REFERENCES prj_project(id) ON DELETE CASCADE,
    user_id             BIGINT          NOT NULL REFERENCES sys_user(id) ON DELETE RESTRICT,
    lane_metrics        JSONB           NOT NULL DEFAULT '{}',
    intersection_los    JSONB           NOT NULL DEFAULT '{}',
    heatmap_config      JSONB           NOT NULL DEFAULT '{}',
    flight_line_data    JSONB           NOT NULL DEFAULT '{}',
    generated_at        TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    is_deleted          BOOLEAN         NOT NULL DEFAULT FALSE
);

CREATE INDEX idx_report_project_id ON rpt_evaluation_report(project_id);
CREATE INDEX idx_report_user_id ON rpt_evaluation_report(user_id);
CREATE INDEX idx_report_generated_at ON rpt_evaluation_report(generated_at DESC);

CREATE TRIGGER trg_report_updated_at
    BEFORE UPDATE ON rpt_evaluation_report
    FOR EACH ROW
EXECUTE FUNCTION tf_set_updated_at();

COMMENT ON TABLE  rpt_evaluation_report                  IS '交通评估报告';
COMMENT ON COLUMN rpt_evaluation_report.id               IS '主键，UUID自动生成';
COMMENT ON COLUMN rpt_evaluation_report.project_id       IS '所属工程ID，外键关联prj_project.id，CASCADE删除';
COMMENT ON COLUMN rpt_evaluation_report.user_id          IS '用户ID，行级数据隔离，外键关联sys_user.id，RESTRICT删除';
COMMENT ON COLUMN rpt_evaluation_report.lane_metrics     IS '车道级指标JSONB：交通量/速度/密度/排队长度';
COMMENT ON COLUMN rpt_evaluation_report.intersection_los IS '交叉口LOS评级JSONB：延误/LOS等级';
COMMENT ON COLUMN rpt_evaluation_report.heatmap_config   IS '热力图配置JSONB：颜色映射/渲染参数';
COMMENT ON COLUMN rpt_evaluation_report.flight_line_data IS '交通路线飞线JSONB：车辆轨迹与导航路径';
COMMENT ON COLUMN rpt_evaluation_report.generated_at     IS '报告生成时间';
COMMENT ON COLUMN rpt_evaluation_report.created_at       IS '创建时间';
COMMENT ON COLUMN rpt_evaluation_report.updated_at       IS '更新时间，触发器自动维护';
COMMENT ON COLUMN rpt_evaluation_report.is_deleted       IS '软删除标记';

-- ============================================================
