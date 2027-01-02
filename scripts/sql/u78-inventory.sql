-- psql -XqAt -v ON_ERROR_STOP=1. Keep the comparison output private.
BEGIN READ ONLY;
SET LOCAL search_path = urbanmicro, extensions;
SET LOCAL timezone = 'UTC';
SET LOCAL datestyle = 'ISO, YMD';

-- Hash ordered full rows, including deleted records and the exact EWKB of the bounding box.
-- Aggregate fixed-size row digests so we never print account fields or project payloads.
WITH rows_by_table AS (
    SELECT 'sys_user' AS tbl, id::text AS key, to_jsonb(t) AS payload FROM sys_user t
    UNION ALL SELECT 'prj_project', id::text, to_jsonb(t) || jsonb_build_object('bbox', ST_AsEWKB(bbox, 'XDR')) FROM prj_project t
    UNION ALL SELECT 'prj_snapshot', id::text, to_jsonb(t) FROM prj_snapshot t
    UNION ALL SELECT 'prj_template', id::text, to_jsonb(t) FROM prj_template t
    UNION ALL SELECT 'rpt_evaluation_report', id::text, to_jsonb(t) FROM rpt_evaluation_report t
)
SELECT c.relname, count(r.key),
       encode(sha256(string_agg(sha256(convert_to(r.payload::text, 'UTF8')), ''::bytea
                                ORDER BY r.key COLLATE "C")), 'hex')
FROM pg_class c LEFT JOIN rows_by_table r ON r.tbl = c.relname
WHERE c.relnamespace = 'urbanmicro'::regnamespace AND c.relkind = 'r'
GROUP BY c.relname ORDER BY c.relname;

SELECT 'db', current_setting('server_version_num'), pg_encoding_to_char(encoding), datcollate, datctype
FROM pg_database WHERE datname = current_database();
SELECT 'extension', extname, extversion, extnamespace::regnamespace
FROM pg_extension ORDER BY extname;
SELECT 'sequence', last_value, is_called, pg_get_serial_sequence('sys_user','id') FROM sys_user_id_seq;
SELECT 'enum', t.typname, array_agg(e.enumlabel ORDER BY e.enumsortorder)
FROM pg_type t JOIN pg_enum e ON e.enumtypid = t.oid
WHERE t.typnamespace = 'urbanmicro'::regnamespace GROUP BY t.typname ORDER BY t.typname;
SELECT 'index', indexname, indexdef FROM pg_indexes WHERE schemaname = 'urbanmicro' ORDER BY indexname;
SELECT 'constraint', conrelid::regclass, conname, convalidated, pg_get_constraintdef(oid)
FROM pg_constraint WHERE connamespace = 'urbanmicro'::regnamespace ORDER BY conrelid::regclass::text, conname;
SELECT 'trigger', tgname, tgenabled, pg_get_triggerdef(pg_trigger.oid)
FROM pg_trigger JOIN pg_class c ON c.oid = tgrelid
WHERE c.relnamespace = 'urbanmicro'::regnamespace AND NOT tgisinternal ORDER BY tgname;
SELECT 'function', proname, proconfig, encode(sha256(convert_to(pg_get_functiondef(oid), 'UTF8')), 'hex')
FROM pg_proc WHERE pronamespace = 'urbanmicro'::regnamespace ORDER BY proname;
SELECT 'ownership', user_id IS NULL, is_deleted, category, count(*) FROM prj_template
GROUP BY 2,3,4 ORDER BY 2,3,4;
SELECT 'projects', version, is_deleted, count(*) FROM prj_project GROUP BY 2,3 ORDER BY 2,3;
SELECT 'history', version, is_deleted, count(*) FROM prj_snapshot GROUP BY 2,3 ORDER BY 2,3;
SELECT 'variants', count(*) FROM prj_template t CROSS JOIN LATERAL jsonb_each(t.snapshot_data->'variants')
WHERE user_id IS NULL AND NOT is_deleted;
SELECT 'public_usage', has_schema_privilege('public', 'urbanmicro', 'USAGE');
COMMIT;
