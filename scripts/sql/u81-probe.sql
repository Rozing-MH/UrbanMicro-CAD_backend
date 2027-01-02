-- Only on a fresh local clone, after the original manifest comparison.
BEGIN;
SET LOCAL search_path = public, extensions;
DO $probe$
DECLARE
    project uuid;
    owner_id bigint;
    version_before int;
    report uuid;
    stamp timestamptz;
BEGIN
    SELECT id,user_id,version INTO STRICT project,owner_id,version_before FROM prj_project ORDER BY id LIMIT 1;
    UPDATE sys_user SET updated_at='-infinity' WHERE id=owner_id RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'user timestamp'; END IF;
    UPDATE prj_project SET updated_at='-infinity', bbox=ST_MakeEnvelope(1,1,2,2,4326)
        WHERE id=project RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() OR NOT EXISTS(SELECT FROM prj_project WHERE id=project AND version=version_before
        AND ST_SRID(bbox)=4326 AND bbox && ST_MakeEnvelope(0,0,3,3,4326)) THEN RAISE EXCEPTION 'project timestamp or geometry'; END IF;
    UPDATE prj_project SET rule_data=jsonb_build_object('u81',gen_random_uuid()) WHERE id=project;
    IF (SELECT version FROM prj_project WHERE id=project)<>version_before+1 THEN RAISE EXCEPTION 'version'; END IF;
    UPDATE prj_snapshot SET updated_at='-infinity' WHERE id=(SELECT id FROM prj_snapshot ORDER BY id LIMIT 1)
        RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'snapshot timestamp'; END IF;
    UPDATE prj_template SET updated_at='-infinity' WHERE id=(SELECT id FROM prj_template ORDER BY id LIMIT 1)
        RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'template timestamp'; END IF;
    INSERT INTO rpt_evaluation_report(project_id,user_id) VALUES(project,owner_id) RETURNING id INTO STRICT report;
    UPDATE rpt_evaluation_report SET updated_at='-infinity' WHERE id=report RETURNING updated_at INTO STRICT stamp;
    IF stamp IS DISTINCT FROM now() THEN RAISE EXCEPTION 'report timestamp'; END IF;
    BEGIN
        INSERT INTO rpt_evaluation_report(project_id,user_id) VALUES(gen_random_uuid(),owner_id);
        RAISE EXCEPTION 'missing FK rejection';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
END $probe$;
ROLLBACK;
