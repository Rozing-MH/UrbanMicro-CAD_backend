-- Reviewed U81 legacy schema only. Requires explicit export permission and prior dependency review.
-- Replace U81_PUBLIC_KEY_BASE64 with a public encryption key. Never pass a secret key.
-- One result: encrypted OpenPGP payload and transport checksum. Do not log the result.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '8s';
SET LOCAL lock_timeout = '1s';
SET LOCAL row_security = off;
SET LOCAL timezone = 'UTC';
SET LOCAL datestyle = 'ISO, YMD';
SET LOCAL intervalstyle = 'postgres';
SET LOCAL extra_float_digits = 3;
SET LOCAL bytea_output = 'hex';
-- BEGIN U81 INVENTORY
WITH tbl AS (
  SELECT * FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r'
    AND relname IN ('sys_user','prj_project','prj_snapshot','prj_template','rpt_evaluation_report')
), attrs AS (
  SELECT a.*,t.relname,pg_get_expr(d.adbin,d.adrelid) AS expr FROM tbl t
  JOIN pg_attribute a ON t.oid=a.attrelid
  LEFT JOIN pg_attrdef d ON d.adrelid=t.oid AND d.adnum=a.attnum
  WHERE a.attnum>0 AND NOT a.attisdropped
), types AS (
  SELECT * FROM pg_type WHERE typnamespace='public'::regnamespace AND typtype='e'
    AND oid IN (SELECT atttypid FROM attrs)
), trg AS (
  SELECT g.* FROM pg_trigger g JOIN tbl t ON g.tgrelid=t.oid WHERE NOT g.tgisinternal
), funcs AS (
  SELECT * FROM pg_proc WHERE oid IN (SELECT tgfoid FROM trg)
), seq AS (
  SELECT c.*,s.* FROM pg_class c JOIN pg_sequence s ON c.oid=s.seqrelid
  WHERE c.oid='public.sys_user_id_seq'::regclass
), objects AS (
  SELECT 'table' AS kind,relname AS name,relowner AS owner,relacl AS acl FROM tbl
  UNION ALL SELECT 'sequence',relname,relowner,relacl FROM seq
  UNION ALL SELECT 'type',typname,typowner,typacl FROM types
  UNION ALL SELECT 'function',proname,proowner,proacl FROM funcs
), data_rows AS (
  SELECT 'sys_user' AS name,id::text AS k,to_jsonb(r) AS rowval FROM ONLY public.sys_user r
  UNION ALL
  SELECT 'prj_project' AS name,id::text AS k,to_jsonb(r) || jsonb_build_object('bbox',encode(extensions.st_asewkb(bbox,'XDR'),'hex')) AS rowval FROM ONLY public.prj_project r
  UNION ALL
  SELECT 'prj_snapshot' AS name,id::text AS k,to_jsonb(r) AS rowval FROM ONLY public.prj_snapshot r
  UNION ALL
  SELECT 'prj_template' AS name,id::text AS k,to_jsonb(r) AS rowval FROM ONLY public.prj_template r
  UNION ALL
  SELECT 'rpt_evaluation_report' AS name,id::text AS k,to_jsonb(r) AS rowval FROM ONLY public.rpt_evaluation_report r
), payload AS (
  SELECT t.relname, count(d.k) AS n,
    coalesce(jsonb_agg(d.rowval ORDER BY d.k COLLATE "C") FILTER (WHERE d.k IS NOT NULL),'[]') AS rows
  FROM tbl t LEFT JOIN data_rows d ON d.name=t.relname GROUP BY t.relname
), capture AS (
 SELECT jsonb_build_object(
  'tables',(SELECT jsonb_object_agg(relname,jsonb_build_array(relrowsecurity,relforcerowsecurity,relreplident,relpersistence)) FROM tbl),
  'columns',(SELECT jsonb_agg(jsonb_build_array(relname,attname,format_type(atttypid,atttypmod),
        attnotnull,attidentity,attgenerated,expr) ORDER BY relname::text COLLATE "C",attnum) FROM attrs),
  'enums',(SELECT jsonb_object_agg(typname,(SELECT jsonb_agg(enumlabel ORDER BY enumsortorder)
      FROM pg_enum WHERE enumtypid=types.oid)) FROM types),
  'sequence',(SELECT jsonb_build_array(seqtypid::regtype,seqstart,seqincrement,seqmin::text,seqmax::text,seqcache,seqcycle,
     pg_get_serial_sequence('public.sys_user','id'),v.last_value::text,v.is_called) FROM seq CROSS JOIN public.sys_user_id_seq v),
  'constraints',(SELECT jsonb_agg(jsonb_build_array(t.relname,conname,contype,pg_get_constraintdef(c.oid),convalidated)
     ORDER BY t.relname::text COLLATE "C",conname::text COLLATE "C")
     FROM pg_constraint c JOIN tbl t ON c.conrelid=t.oid),
  'indexes',(SELECT jsonb_agg(jsonb_build_array(i.relname,pg_get_indexdef(i.oid),
     EXISTS(SELECT FROM pg_constraint c WHERE c.conindid=i.oid AND c.contype IN ('p','u','x')),indisvalid,indisready)
     ORDER BY i.relname::text COLLATE "C") FROM pg_index x JOIN pg_class i ON x.indexrelid=i.oid JOIN tbl t ON t.oid=x.indrelid),
  'functions',(SELECT jsonb_object_agg(proname,pg_get_functiondef(oid)) FROM funcs),
  'triggers',(SELECT jsonb_agg(jsonb_build_array(tgname,pg_get_triggerdef(oid),tgenabled)
     ORDER BY tgname::text COLLATE "C") FROM trg),
  'owners',(SELECT jsonb_object_agg(name,pg_get_userbyid(owner)) FROM objects),
  'acl',(SELECT jsonb_agg(jsonb_build_array(kind,name,pg_get_userbyid(a.grantor),
     CASE WHEN a.grantee=0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee) END,a.privilege_type,a.is_grantable)
     ORDER BY name::text COLLATE "C",pg_get_userbyid(a.grantor)::text COLLATE "C",
       pg_get_userbyid(a.grantee)::text COLLATE "C",a.privilege_type COLLATE "C") FROM objects
     CROSS JOIN LATERAL aclexplode(coalesce(acl,acldefault((CASE kind WHEN 'function' THEN 'f' WHEN 'type' THEN 'T'
         WHEN 'sequence' THEN 'S' ELSE 'r' END)::"char",owner))) a),
  'policies',(SELECT count(*) FROM pg_policy WHERE polrelid IN (SELECT oid FROM tbl)),
  'column_grants',(SELECT count(*) FROM attrs WHERE attacl IS NOT NULL),
  'external_fks',(SELECT count(*) FROM pg_constraint WHERE contype='f' AND
     ((conrelid IN (SELECT oid FROM tbl)) <> (confrelid IN (SELECT oid FROM tbl)))),
  'counts',(SELECT jsonb_object_agg(relname,n) FROM payload),
  'hashes',(SELECT jsonb_object_agg(relname,encode(sha256(convert_to(rows::text,'UTF8')),'hex')) FROM payload)
 ) AS manifest
)
-- END U81 INVENTORY
, bundle AS (
  SELECT convert_to(jsonb_build_object('format','U81-1','utc',transaction_timestamp(),'snapshot',pg_current_snapshot()::text,
    'version',current_setting('server_version'),'postgis',(SELECT extversion FROM pg_extension WHERE extname='postgis'),
    'manifest',manifest,'records',(SELECT jsonb_object_agg(relname,rows::text) FROM payload),
    'defaults',(SELECT jsonb_agg(jsonb_build_array(d.defaclobjtype,pg_get_userbyid(a.grantee),a.privilege_type,a.is_grantable))
      FROM pg_default_acl d CROSS JOIN LATERAL aclexplode(d.defaclacl) a WHERE d.defaclrole='postgres'::regrole
       AND d.defaclnamespace='public'::regnamespace AND a.grantee IN ('anon'::regrole,'authenticated'::regrole,'service_role'::regrole)),
    'postgis_schema','extensions','opclass','gist_geometry_ops_2d')::text,'UTF8') AS plain
  FROM capture WHERE current_database()='postgres' AND NOT pg_is_in_recovery()
    AND current_setting('transaction_read_only')='on' AND (SELECT count(*) FROM tbl)=5
    AND (SELECT count(*) FROM trg)=6 AND (SELECT count(*) FROM funcs)=2
    AND (SELECT count(*) FROM types)=2 AND (SELECT count(*) FROM attrs)=46
    AND (SELECT count(*) FROM pg_policy WHERE polrelid IN (SELECT oid FROM tbl))=0
    AND NOT EXISTS(SELECT FROM tbl WHERE row_security_active(oid))
), encrypted AS MATERIALIZED (
  SELECT extensions.pgp_pub_encrypt_bytea(plain,decode('U81_PUBLIC_KEY_BASE64','base64'),'cipher-algo=aes256,compress-algo=2,compress-level=6') AS blob FROM bundle
)
SELECT current_setting('transaction_read_only') AS ro,octet_length(blob) AS bytes,
  encode(sha256(blob),'hex') AS digest,replace(encode(blob,'base64'),E'\n','') AS envelope FROM encrypted;
ROLLBACK;
