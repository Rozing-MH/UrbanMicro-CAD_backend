BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '8s';
SET LOCAL lock_timeout = '1s';
-- U81-B. Catalog only. Confirm project identity and permission before running.
-- Keep exact business row counts separate. No role changes or application queries.
WITH t AS (
    SELECT c.* FROM pg_class c
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r'
      AND c.relname IN ('sys_user','prj_project','prj_snapshot','prj_template','rpt_evaluation_report')
), cols AS (
    SELECT a.* FROM pg_attribute a JOIN t ON t.oid = a.attrelid
    WHERE a.attnum > 0 AND NOT a.attisdropped
), tr AS (
    SELECT g.* FROM pg_trigger g JOIN t ON t.oid = g.tgrelid WHERE NOT g.tgisinternal
), funcs AS (
    SELECT p.* FROM pg_proc p WHERE p.oid IN (SELECT tgfoid FROM tr)
), enums AS (
    SELECT e.* FROM pg_type e WHERE e.typnamespace = 'public'::regnamespace AND e.typtype = 'e'
      AND e.typname IN ('enum_user_role','enum_template_category','enum_lane_direction',
        'enum_median_type','enum_elevation_mode','enum_turn_direction','enum_lane_marking_type','enum_transition_curve_type')
), seq AS (
    SELECT c.oid, c.relname, d.refobjid AS tbl, d.refobjsubid AS col
    FROM pg_class c JOIN pg_depend d ON d.objid = c.oid AND d.classid = 'pg_class'::regclass
    WHERE c.relkind = 'S' AND d.deptype IN ('a','i') AND d.refclassid = 'pg_class'::regclass
      AND d.refobjid IN (SELECT oid FROM t)
), fk AS (
    SELECT * FROM pg_constraint WHERE contype = 'f'
      AND (conrelid IN (SELECT oid FROM t) OR confrelid IN (SELECT oid FROM t))
), objects(classid,objid) AS (
    SELECT 'pg_class'::regclass, oid FROM t
    UNION SELECT 'pg_class'::regclass, oid FROM seq
    UNION SELECT 'pg_class'::regclass, indexrelid FROM pg_index WHERE indrelid IN (SELECT oid FROM t)
    UNION SELECT 'pg_constraint'::regclass, oid FROM pg_constraint WHERE conrelid IN (SELECT oid FROM t)
    UNION SELECT 'pg_trigger'::regclass, oid FROM pg_trigger WHERE tgrelid IN (SELECT oid FROM t)
    UNION SELECT 'pg_attrdef'::regclass, oid FROM pg_attrdef WHERE adrelid IN (SELECT oid FROM t)
    UNION SELECT 'pg_proc'::regclass, oid FROM funcs
    UNION SELECT 'pg_type'::regclass, oid FROM enums
    UNION SELECT 'pg_type'::regclass, reltype FROM t
    UNION SELECT 'pg_type'::regclass, typarray FROM pg_type
          WHERE oid IN (SELECT reltype FROM t UNION SELECT oid FROM enums)
), edges AS (
    -- Cross the object boundary in both directions, collapsing subobject duplicates.
    SELECT DISTINCT d.classid, d.objid, d.refclassid, d.refobjid, d.deptype,
           a.objid IS NOT NULL AS outbound
    FROM pg_depend d
    LEFT JOIN objects a ON (d.classid,d.objid)=(a.classid,a.objid)
    LEFT JOIN objects b ON (d.refclassid,d.refobjid)=(b.classid,b.objid)
    WHERE (a.objid IS NULL) <> (b.objid IS NULL)
), roles AS (
    SELECT oid, rolname::text, rolcanlogin, rolbypassrls FROM pg_roles
    WHERE rolname IN ('anon','authenticated','service_role')
    UNION ALL SELECT 0::oid, 'PUBLIC', false, false
), grants AS (
    SELECT 'table' AS kind, t.relowner AS owner_id, (aclexplode(t.relacl)).grantee AS grantee FROM t
    UNION ALL SELECT 'column', t.relowner,(aclexplode(a.attacl)).grantee FROM cols a JOIN t ON t.oid=a.attrelid
    UNION ALL SELECT 'function', f.proowner,(aclexplode(f.proacl)).grantee FROM funcs f
    UNION ALL SELECT 'sequence', c.relowner,(aclexplode(c.relacl)).grantee FROM pg_class c JOIN seq ON seq.oid=c.oid
    UNION ALL SELECT 'enum', e.typowner,(aclexplode(e.typacl)).grantee FROM enums e
)
SELECT current_setting('transaction_read_only') AS ro, statement_timestamp() AS checked_at,
    current_setting('transaction_isolation') AS isolation, current_setting('server_version') AS version,
    current_database() = 'postgres' AS expected_db, NOT pg_is_in_recovery() AS primary_db,
    to_regnamespace('urbanmicro') IS NOT NULL AS target_exists,
    (SELECT jsonb_object_agg(e.extname, jsonb_build_array(n.nspname, e.extversion))
     FROM pg_extension e JOIN pg_namespace n ON e.extnamespace = n.oid
     WHERE e.extname IN ('postgis','uuid-ossp','pgcrypto','pg_cron','pg_net','http')) AS extensions,
    (SELECT jsonb_object_agg(t.relname, jsonb_build_object(
      'cols', (SELECT count(*) FROM cols WHERE attrelid=t.oid),
      'required', (SELECT count(*) FROM cols WHERE attrelid=t.oid AND attnotnull),
      'defaults', (SELECT count(*) FROM pg_attrdef WHERE adrelid=t.oid),
      'indexes', (SELECT count(*) FROM pg_index WHERE indrelid=t.oid),
      'bad_indexes', (SELECT count(*) FROM pg_index WHERE indrelid=t.oid AND NOT (indisvalid AND indisready AND indislive)),
      'constraints', (SELECT array_agg(contype ORDER BY contype) FROM pg_constraint WHERE conrelid=t.oid),
      'triggers', (SELECT count(*) FROM tr WHERE tgrelid=t.oid),
      'rls', t.relrowsecurity, 'forced', t.relforcerowsecurity,
      'policies', (SELECT count(*) FROM pg_policy WHERE polrelid=t.oid),
      'postgres_owner', t.relowner='postgres'::regrole, 'rls_filters_session',row_security_active(t.oid),
      'permanent', t.relpersistence='p', 'bytes',pg_total_relation_size(t.oid)
    )) FROM t) AS tables,
    (SELECT jsonb_agg(jsonb_build_array(conrelid::regclass,attname,confrelid::regclass,
            confdeltype, confupdtype, convalidated) ORDER BY conrelid, attnum)
     FROM fk JOIN cols ON attrelid=conrelid AND attnum=ANY(conkey)) AS fk_columns,
    (SELECT count(*) FROM fk WHERE conrelid NOT IN (SELECT oid FROM t)
      OR confrelid NOT IN (SELECT oid FROM t)) AS external_fks,
    (SELECT count(*) FROM pg_constraint WHERE conrelid IN (SELECT oid FROM t) AND NOT convalidated) AS unvalidated,
    (SELECT jsonb_agg(jsonb_build_array(tgrelid::regclass,tgname,tgfoid::regproc,tgenabled,tgtype)
        ORDER BY tgname) FROM tr) AS triggers,
    (SELECT jsonb_agg(jsonb_build_array(oid::regproc,prosecdef,proowner='postgres'::regrole,
        EXISTS (SELECT FROM unnest(proconfig) v WHERE v LIKE 'search_path=%'),
        prosrc ~* '\m(execute|dblink|http|net|vault|storage|auth)\M')) FROM funcs) AS function_flags,
    (SELECT jsonb_agg(jsonb_build_array(s.oid::regclass, tbl::regclass, attname, attidentity, seqtypid::regtype, seqincrement, seqcycle))
     FROM seq s JOIN cols ON attrelid=tbl AND attnum=col JOIN pg_sequence ON seqrelid=s.oid) AS sequences,
    (SELECT jsonb_object_agg(e.typname, (SELECT count(*) FROM cols WHERE atttypid=e.oid)) FROM enums e) AS enum_columns,
    (SELECT jsonb_agg(jsonb_build_array(attrelid::regclass,attname,format_type(atttypid,atttypmod)))
     FROM cols WHERE atttypid IN ('oid'::regtype,'bytea'::regtype) OR atttypid IN
       (SELECT oid FROM pg_type WHERE typnamespace <> 'pg_catalog'::regnamespace)) AS special_columns,
    (SELECT count(*) FROM pg_inherits WHERE inhrelid IN (SELECT oid FROM t) OR inhparent IN (SELECT oid FROM t)) AS inheritance,
    (SELECT count(*) FROM pg_publication_tables WHERE schemaname='public' AND tablename IN (SELECT relname FROM t)) AS publications,
    (SELECT jsonb_agg(jsonb_build_array(classid::regclass,refclassid::regclass,deptype,n))
     FROM (SELECT classid,refclassid,deptype,count(*) n FROM edges WHERE NOT outbound
           GROUP BY classid,refclassid,deptype) q) AS incoming,
    (SELECT jsonb_agg(jsonb_build_array(k,dep,n))
     FROM (SELECT refclassid::regclass AS k,
           CASE WHEN refclassid='pg_namespace'::regclass AND refobjid='public'::regnamespace THEN 'public'
                WHEN refclassid='pg_class'::regclass THEN refobjid::regclass::text
                WHEN refclassid='pg_proc'::regclass THEN refobjid::regproc::text
                WHEN refclassid='pg_type'::regclass THEN refobjid::regtype::text
                WHEN refclassid='pg_opclass'::regclass THEN (SELECT opcname::text FROM pg_opclass WHERE oid=refobjid)
                WHEN refclassid='pg_language'::regclass THEN (SELECT lanname::text FROM pg_language WHERE oid=refobjid)
                ELSE 'other' END AS dep, count(*) n FROM edges WHERE outbound GROUP BY 1,2) q) AS outgoing,
    (SELECT count(DISTINCT rw.ev_class) FROM pg_depend d JOIN pg_rewrite rw
        ON d.classid='pg_rewrite'::regclass AND d.objid=rw.oid
     WHERE d.refclassid='pg_class'::regclass AND d.refobjid IN (SELECT oid FROM t)) AS view_or_rule_relations,
    (SELECT count(*) FROM pg_trigger WHERE tgfoid IN (SELECT oid FROM funcs)
       AND tgrelid NOT IN (SELECT oid FROM t)) AS other_trigger_users,
    -- Count possible references without returning source text. Dynamic names may be missed.
    (SELECT count(*) FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
     WHERE n.nspname NOT IN ('pg_catalog','information_schema') AND p.prokind IN ('f','p')
       AND p.prosrc ~* '\m(sys_user|prj_project|prj_snapshot|prj_template|rpt_evaluation_report|sys_user_id_seq|tf_set_updated_at|tf_project_version_increment)\M'
       AND p.oid NOT IN (SELECT oid FROM funcs)) AS other_routine_name_hits,
    (SELECT count(*) FROM pg_proc WHERE pronamespace='public'::regnamespace
       AND prokind IN ('f','p') AND prosrc ~* '\mexecute\M') AS public_dynamic_candidates,
    (SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','p','v','m','f')
        AND oid NOT IN (SELECT oid FROM t)) AS other_public_relations,
    (SELECT jsonb_object_agg(r.rolname, jsonb_build_object(
       'login',rolcanlogin,'bypass',rolbypassrls,
       'usage',has_schema_privilege(r.oid,'public','USAGE'),
       'crud',(SELECT count(*) FROM t WHERE has_table_privilege(r.oid,t.oid,'SELECT')
          AND has_table_privilege(r.oid,t.oid,'INSERT') AND has_table_privilege(r.oid,t.oid,'UPDATE')
          AND has_table_privilege(r.oid,t.oid,'DELETE')),
       'truncate',(SELECT count(*) FROM t WHERE has_table_privilege(r.oid,t.oid,'TRUNCATE')),
       'sequence_usage',(SELECT count(*) FROM seq WHERE has_sequence_privilege(r.oid,seq.oid,'USAGE')),
       'function_execute',(SELECT count(*) FROM funcs WHERE has_function_privilege(r.oid,funcs.oid,'EXECUTE')),
       'public_defaults',(SELECT array_agg(DISTINCT da.defaclobjtype) FROM pg_default_acl da
           CROSS JOIN LATERAL aclexplode(da.defaclacl) a
           WHERE da.defaclrole='postgres'::regrole AND da.defaclnamespace='public'::regnamespace
             AND a.grantee=r.oid)
    )) FROM roles r) AS privileges,
    (SELECT jsonb_agg(jsonb_build_array(c.relkind,n.nspname='pg_toast',c.oid=t.reltoastrelid,t.relname))
     FROM pg_depend d JOIN t ON d.refobjid=t.oid JOIN pg_class c ON c.oid=d.objid
     JOIN pg_namespace n ON n.oid=c.relnamespace
     WHERE d.classid='pg_class'::regclass AND d.refclassid='pg_class'::regclass AND d.deptype='i') AS internal_relations,
    (SELECT jsonb_agg(jsonb_build_array(a.attrelid::regclass,a.attname,b.attrelid::regclass,b.attname))
     FROM fk JOIN cols a ON a.attrelid=fk.conrelid AND a.attnum=fk.conkey[1]
             JOIN cols b ON b.attrelid=fk.confrelid AND b.attnum=fk.confkey[1]
     WHERE cardinality(fk.conkey)=1) AS key_map,
    (SELECT jsonb_agg(jsonb_build_array(adrelid::regclass,attname,
        CASE WHEN pg_get_expr(adbin,adrelid) ~ 'gen_random_uuid\(' THEN 'gen_random_uuid'
             WHEN pg_get_expr(adbin,adrelid) ~ 'uuid_generate_v4\(' THEN 'uuid_generate_v4'
             ELSE 'other' END))
     FROM pg_attrdef JOIN cols ON attrelid=adrelid AND attnum=adnum WHERE atttypid='uuid'::regtype) AS uuid_defaults,
    (SELECT jsonb_agg(jsonb_build_array(c.relname, am.amname, opc.opcname, e.extname))
     FROM pg_index i JOIN pg_class c ON c.oid=i.indrelid JOIN pg_opclass opc ON opc.oid=ANY(i.indclass)
     JOIN pg_am am ON am.oid=opc.opcmethod JOIN pg_depend d ON d.objid=opc.oid AND d.classid='pg_opclass'::regclass
     JOIN pg_extension e ON e.oid=d.refobjid AND d.refclassid='pg_extension'::regclass AND d.deptype='e'
     WHERE i.indrelid IN (SELECT oid FROM t)) AS extension_indexes,
    (SELECT count(*) FROM grants WHERE owner_id<>'postgres'::regrole) AS acl_nonpostgres_owner_entries,
    (SELECT count(DISTINCT grantee) FROM grants WHERE grantee NOT IN
      (0::oid,'postgres'::regrole,'anon'::regrole,'authenticated'::regrole,'service_role'::regrole)) AS extra_direct_grantees,
    (SELECT count(*) FROM pg_roles r WHERE r.rolname IN ('anon','authenticated')
      AND (pg_has_role(r.oid,'postgres','MEMBER') OR pg_has_role(r.oid,'service_role','MEMBER'))) AS api_members_of_privileged_roles,
    (SELECT count(*) FROM pg_depend d JOIN enums e ON e.oid=d.refobjid
       WHERE d.refclassid='pg_type'::regclass AND d.deptype='n'
         AND e.oid NOT IN (SELECT atttypid FROM cols)) AS normal_refs_to_unused_enums,
    (SELECT count(*) FROM pg_trigger WHERE tgrelid IN (SELECT oid FROM t) AND tgisinternal AND tgenabled NOT IN ('O','A')) AS inactive_internal_triggers,
    (SELECT count(*) FROM pg_class WHERE oid IN (SELECT oid FROM seq) AND relowner<>'postgres'::regrole) AS nonpostgres_sequences,
    (SELECT count(*) FROM enums WHERE typowner<>'postgres'::regrole) AS nonpostgres_enums,
    (SELECT count(*) FROM pg_constraint WHERE conrelid IN (SELECT oid FROM t) AND contype='f') AS own_fk_count;
ROLLBACK;
