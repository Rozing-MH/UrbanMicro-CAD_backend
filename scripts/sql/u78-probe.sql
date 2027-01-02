-- Only on the restored trial. All grants and writes roll back, including test roles.
BEGIN;
CREATE ROLE u78_app NOLOGIN;
CREATE ROLE u78_outsider NOLOGIN;
GRANT USAGE ON SCHEMA urbanmicro, extensions TO u78_app;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA urbanmicro TO u78_app;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA urbanmicro TO u78_app;
SET LOCAL search_path = urbanmicro, extensions;
SET LOCAL ROLE u78_app;

DO $probe$
DECLARE
    owner_id bigint;
    project uuid;
    report uuid;
    personal uuid;
    old_version int;
    stamp timestamptz;
BEGIN
    IF current_schema <> 'urbanmicro' OR has_schema_privilege('u78_outsider','urbanmicro','USAGE')
       OR has_schema_privilege(current_user,'urbanmicro','CREATE') THEN
        RAISE EXCEPTION 'unexpected schema permissions';
    END IF;
    PERFORM check_scene_sections(snapshot_data) FROM prj_template
        WHERE user_id IS NULL AND NOT is_deleted AND category NOT IN ('ROAD_SECTION','SYSTEM_CONFIG');

    -- Each timestamp trigger must override the supplied timestamp.
    SELECT id, user_id, version INTO STRICT project, owner_id, old_version
        FROM prj_project ORDER BY id LIMIT 1;
    UPDATE sys_user SET updated_at = '-infinity' WHERE id = owner_id RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'user timestamp'; END IF;
    UPDATE prj_project SET updated_at = '-infinity' WHERE id = project RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() OR (SELECT version FROM prj_project WHERE id = project) <> old_version
        THEN RAISE EXCEPTION 'metadata-only update'; END IF;
    UPDATE prj_project SET rule_data = jsonb_set(rule_data, '{u78}', to_jsonb(gen_random_uuid())) WHERE id = project;
    IF (SELECT version FROM prj_project WHERE id = project) <> old_version + 1
        THEN RAISE EXCEPTION 'project version'; END IF;
    UPDATE prj_snapshot SET updated_at = '-infinity' WHERE id = (SELECT id FROM prj_snapshot ORDER BY id LIMIT 1)
        RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'snapshot timestamp'; END IF;

    INSERT INTO rpt_evaluation_report(project_id, user_id) VALUES (project, owner_id) RETURNING id INTO report;
    UPDATE rpt_evaluation_report SET updated_at = '-infinity' WHERE id = report RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'report timestamp'; END IF;
    INSERT INTO prj_template(user_id, name, category, snapshot_data)
        VALUES (owner_id, 'U78', 'CUSTOM', '{"test":true}') RETURNING id INTO personal;
    UPDATE prj_template SET updated_at = '-infinity' WHERE id = personal RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'template timestamp'; END IF;
    BEGIN
        UPDATE prj_template SET user_id = NULL WHERE id = personal;
        RAISE EXCEPTION 'invalid system scene accepted';
    EXCEPTION WHEN raise_exception THEN
        IF SQLERRM <> 'Missing system scene variants' THEN RAISE; END IF;
    END;
END $probe$;
ROLLBACK;
