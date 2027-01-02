-- U79. Run as a single read-only transaction. Catalog metadata only.
-- No query reads application rows. reltuples = -1 means the estimate is unknown.
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '8s';
SET LOCAL lock_timeout = '1s';

SELECT current_setting('server_version') AS version,
       current_setting('transaction_read_only') AS read_only,
       current_setting('server_encoding') AS encoding,
       current_database() = 'postgres' AS expected_db,
       pg_database_size(current_database()) AS db_bytes,
       pg_is_in_recovery() AS standby,
       current_user = 'postgres' AS postgres_role,
       statement_timestamp() AS measured_at,
       (SELECT jsonb_object_agg(e.extname, jsonb_build_array(e.extversion, n.nspname))
        FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace) AS extensions,
       (SELECT default_version FROM pg_available_extensions WHERE name = 'postgis') AS postgis_default,
       (SELECT count(*) FROM pg_namespace WHERE nspname = 'urbanmicro') AS target_schema,
       (SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'urbanmicro') AS target_relations,
       (SELECT count(*) FROM pg_db_role_setting s CROSS JOIN LATERAL unnest(s.setconfig) cfg
        WHERE cfg LIKE 'pgrst.db_schemas=%' AND s.setrole = to_regrole('authenticator')
          AND s.setdatabase IN (0, (SELECT oid FROM pg_database WHERE datname = current_database()))) AS api_overrides,
       (SELECT jsonb_agg(regexp_split_to_array(split_part(cfg, '=', 2), '\s*,\s*') && ARRAY['urbanmicro'])
        FROM pg_db_role_setting s CROSS JOIN LATERAL unnest(s.setconfig) cfg
        WHERE cfg LIKE 'pgrst.db_schemas=%' AND s.setrole = to_regrole('authenticator')
          AND s.setdatabase IN (0, (SELECT oid FROM pg_database WHERE datname = current_database()))) AS api_override_includes_target;

WITH relations AS (
    SELECT c.oid, c.relname, c.relkind, c.relrowsecurity, c.relforcerowsecurity, c.reltuples,
           CASE WHEN n.nspname IN ('public','urbanmicro') THEN n.nspname ELSE 'other' END AS scope
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE c.relname IN ('sys_user','prj_template','prj_project','prj_snapshot','rpt_evaluation_report','sys_user_id_seq')
), matches AS (
    SELECT scope, relname AS name, relkind::text AS kind,
           CASE WHEN relkind IN ('r','p') THEN jsonb_build_object(
               'rls', relrowsecurity, 'force_rls', relforcerowsecurity,
               'approx_rows', reltuples, 'policies', (SELECT count(*) FROM pg_policy WHERE polrelid = r.oid),
               'triggers', (SELECT count(*) FROM pg_trigger WHERE tgrelid = r.oid AND NOT tgisinternal),
               'has_user_id', EXISTS (SELECT FROM pg_attribute WHERE attrelid = r.oid AND attname = 'user_id' AND NOT attisdropped),
               'indexes', (SELECT count(*) FROM pg_index WHERE indrelid = r.oid)
           ) END AS details
    FROM relations r
    UNION ALL
    SELECT CASE WHEN n.nspname IN ('public','urbanmicro') THEN n.nspname ELSE 'other' END,
           t.typname, 'enum', NULL
    FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace
    WHERE t.typtype = 'e' AND t.typname IN ('enum_user_role','enum_template_category','enum_lane_direction',
        'enum_median_type','enum_elevation_mode','enum_turn_direction','enum_lane_marking_type','enum_transition_curve_type')
    UNION ALL
    SELECT CASE WHEN n.nspname IN ('public','urbanmicro') THEN n.nspname ELSE 'other' END,
           p.proname, 'function', NULL
    FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
    WHERE p.proname IN ('tf_project_version_increment','tf_set_updated_at','check_scene_sections','validate_system_scene')
)
SELECT * FROM matches ORDER BY scope, kind, name;

-- Effective table ACLs and RLS are independent. Defaults here are explicit grants
-- for objects created by postgres, separate from built-in or inherited privileges.
WITH actors AS (
    SELECT rolname::text AS actor, oid, rolbypassrls, rolsuper, rolcreaterole
    FROM pg_roles WHERE rolname IN (current_user,'postgres','anon','authenticated','service_role')
    UNION ALL SELECT 'PUBLIC', 0::oid, false, false, false
)
SELECT CASE WHEN actor = current_user THEN 'session' ELSE actor END AS actor,
       rolsuper, rolbypassrls, rolcreaterole,
       has_database_privilege(a.oid, current_database(), 'CREATE') AS db_create,
       (SELECT jsonb_object_agg(n.nspname, jsonb_build_object(
            'usage', has_schema_privilege(a.oid, n.oid, 'USAGE'),
            'create', has_schema_privilege(a.oid, n.oid, 'CREATE')))
        FROM pg_namespace n WHERE n.nspname IN ('urbanmicro','public','extensions')) AS schemas,
       (SELECT jsonb_object_agg(n.nspname || '.' || c.relname, jsonb_build_object(
            'read', has_table_privilege(a.oid, c.oid, 'SELECT'),
            'insert', has_table_privilege(a.oid, c.oid, 'INSERT'),
            'update', has_table_privilege(a.oid, c.oid, 'UPDATE'),
            'delete', has_table_privilege(a.oid, c.oid, 'DELETE'),
            'truncate', has_table_privilege(a.oid, c.oid, 'TRUNCATE')))
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE c.relkind IN ('r','p') AND n.nspname IN ('urbanmicro','public')
          AND c.relname IN ('sys_user','prj_template','prj_project','prj_snapshot','rpt_evaluation_report')) AS tables,
       (SELECT jsonb_agg(jsonb_build_object('scope',coalesce(n.nspname,'global'), 'kind',d.defaclobjtype,
                                           'privilege',p.privilege_type) ORDER BY n.nspname,d.defaclobjtype,p.privilege_type)
        FROM pg_default_acl d LEFT JOIN pg_namespace n ON n.oid = d.defaclnamespace
        CROSS JOIN LATERAL aclexplode(d.defaclacl) p
        WHERE d.defaclrole = (SELECT oid FROM pg_roles WHERE rolname = 'postgres')
          AND (d.defaclnamespace = 0 OR n.nspname IN ('public','urbanmicro')) AND p.grantee = a.oid
          AND a.actor IN ('PUBLIC','anon','authenticated','service_role')) AS explicit_defaults_by_postgres
FROM actors a ORDER BY actor;

SELECT current_setting('transaction_read_only') AS read_only,
       current_setting('default_transaction_read_only') AS default_read_only,
       (SELECT count(*) FROM pg_namespace WHERE nspname IN ('auth','storage')) AS managed_schemas,
       (SELECT count(*) FROM pg_trigger g JOIN pg_class c ON g.tgrelid=c.oid
        JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public'
        AND c.relname IN ('sys_user','prj_template','prj_project','prj_snapshot','rpt_evaluation_report')
        AND NOT g.tgisinternal AND g.tgenabled IN ('O','A')) AS enabled_public_triggers,
       (SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
        WHERE n.nspname='public' AND c.relname IN ('sys_user','prj_template','prj_project','prj_snapshot','rpt_evaluation_report')
        AND c.relowner IN (SELECT oid FROM pg_roles WHERE rolname IN ('anon','authenticated'))) AS owned_by_api_users,
       (SELECT count(*) FROM pg_roles WHERE rolname IN ('anon','authenticated')
        AND has_database_privilege(oid,current_database(),'CONNECT')) AS api_roles_connect,
       (SELECT count(*) FROM pg_roles WHERE rolname IN ('anon','authenticated') AND rolcanlogin) AS api_roles_login,
       (SELECT count(*) FROM pg_type t JOIN pg_namespace n ON n.oid=t.typnamespace
        WHERE t.typname='geometry' AND n.nspname='extensions'
        AND has_type_privilege(current_user,t.oid,'USAGE')) AS session_geometry_usage,
       (SELECT count(*) FROM pg_namespace n JOIN pg_extension e ON e.extnamespace=n.oid
        WHERE e.extname='postgis' AND has_schema_privilege(current_user,n.oid,'USAGE')) AS session_postgis_usage;

SELECT current_setting('transaction_read_only') AS read_only,
       coalesce(jsonb_agg(g.tgname ORDER BY g.tgname) FILTER (WHERE g.tgenabled IN ('O','A')),'[]') AS matched_triggers
FROM pg_trigger g JOIN pg_class c ON c.oid = g.tgrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND NOT g.tgisinternal
  AND c.relname IN ('sys_user','prj_template','prj_project','prj_snapshot','rpt_evaluation_report')
  AND g.tgname IN ('trg_project_updated_at','trg_project_version_increment','trg_user_updated_at',
                   'trg_template_updated_at','trg_system_scene_sections','trg_snapshot_updated_at','trg_report_updated_at');

ROLLBACK;
