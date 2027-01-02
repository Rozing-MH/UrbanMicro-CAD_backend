# UrbanMicro-CAD Backend

Spring Boot backend for UrbanMicro-CAD.

## U84 · Start the cloud workspace

Follow the [Windows and IntelliJ IDEA startup guide](docs/U84云端启动.md). In this configured workspace the default main class uses the cloud database. The launcher and the UrbanMicro Cloud run configuration use the explicit cloud profile. Open port 5177 for the UI. Keep the private workspace configuration outside Git.

## U83 · Cloud database testing

The [manual test environment](docs/U83云端手测连接.md) on port 5177 now uses Supabase through the transaction pooler. Saves affect the cloud database. The previous local preview is stopped.

## U82 · Supabase data import

The [five-table import](docs/U82五表迁入云端.md) is complete. All 67 rows matched the tested local baseline at import. The private urbanmicro schema is populated. Skip initialization and restore on this target. Legacy public tables remain unchanged.

## U81 · Protect existing Supabase data

The [read-only assessment](docs/U81旧五表只读核查.md) found 20 rows across the five legacy tables. The [catalog query](scripts/sql/u81-dependencies.sql) checks dependencies and permissions without counting application rows. Confirm the project and authorization before repeating any check.

The [encrypted backup and offline restore](docs/U81加密备份与恢复实测.md) verified all 20 rows and the scoped schema. Preserve the encrypted archive, key directory and Windows user profile. Follow the [protection and recovery plan](docs/U81既有业务保护与独立恢复.md) before any migration. Keep the original databases and backups for at least 30 days after successful migration.

D124 allows template reads on the original enum. Missing categories return empty lists. The legacy public schema lacks the editor catalog. For application rollback, use the [matched build and latest urbanmicro recovery point](docs/U81回退与迁移前检查.md). The offline rehearsal covers writes after a simulated switch. Production cutover remains pending.

## U80 · Local PostgreSQL 18 to 17 rehearsal

Use the [isolated restore procedure](docs/U80隔离降版演练.md) with trusted U78 backups. The database check and the [browser check](../Frontend/e2e/u80.mjs) start disposable loopback instances. The latter adds synthetic data to a separate copy. Keep the existing data directory offline. This rehearsal uses PostGIS 3.5.0 on PostgreSQL 17.6 and does not verify the hosted 3.3.7 build.

## U79 · Read-only target assessment

See the [target assessment](docs/U79目标只读核查.md). The [catalog queries](scripts/sql/u79-target.sql) run in a read-only transaction. The target uses PostgreSQL 17 and already has the five application tables in public. Keep those objects intact. The platform listed no backups and point-in-time recovery was off. Verify recovery of existing target data and rehearse on the target version before planning a cutover.

## U78 · Offline restore rehearsal

Follow the [local inventory and restore procedure](docs/U78本地迁移演练.md) for the reviewed PostgreSQL 18.4 backups. From the workspace root, run `node Backend/scripts/u78.mjs "$BackupDirectory"` with PG_BIN and a private temporary directory configured. It restores a database and a private schema in a disposable local cluster, checks the original inventory and tests fallback. It takes no destination connection settings. Keep all backups outside Git.

## U77-C · Road editing settings

D114 adds roadEditing to SYSTEM_CONFIG. The editor uses these settings for new roads, keyboard elevation steps and cost estimates. Saved projects, personal sections and history retain their content. Test upgrade-catalog on a backup copy first. It matches both unmodified factory versions. See the [field definitions](docs/开发设计文档/系统详细设计说明书.md), [rollback](docs/Supabase迁移.md) and [P04](scripts/p04.mjs).

## U77-C · Catalog version and drawing defaults

D113 adds GET /api/templates/catalog/version for the signed-in user's visible templates. Clients compare the opaque value within one editor session. List responses expose only declared counts with matching variants. Run upgrade-catalog on a backup copy to add defaultProfileId to the exact factory settings row. Edited settings and snapshots stay intact. See the [contract](docs/开发设计文档/系统详细设计说明书.md), [rollback](docs/Supabase迁移.md), [P04](scripts/p04.mjs) and [browser regression](../Frontend/e2e/u77c-catalog.mjs).

## U77-C · Road section capabilities

Run `upgrade-catalog` on a backed-up copy. D112 adds explicit ramp flags and junction guides to three matching factory sections. Personal sections, edited rows and project history are preserved. No schema change is needed. See the [field contract](docs/开发设计文档/系统详细设计说明书.md), [rollback steps](docs/Supabase迁移.md), [P04](scripts/p04.mjs) and [browser checks](../Frontend/e2e/u77c-sections.mjs).

## U77-C · Bridge scene settings

Run `upgrade-catalog` on a backed-up copy following the [migration notes](docs/Supabase迁移.md). Only matching factory bridge templates receive scene settings. No table changes are needed. New snapshots embed the resolved river sections. Older clients can drop these fields on save. Preserve later writes before restoring a paired backup. See the [contract](docs/开发设计文档/系统详细设计说明书.md), [P04](scripts/p04.mjs) and [browser checks](../Frontend/e2e/u77c.mjs).

## U77-B · Session and project access

Registration accepts username and password. Legacy email input is ignored. The editor verifies the original owner after a session change. Report list, detail and both downloads require an active project owned by the caller. Soft deletion retains the archive rows. Conflicting lane arrows block writes, while old snapshots remain readable. See the [API contract](docs/开发设计文档/系统详细设计说明书.md) and [paired regression](../Frontend/e2e/README.md). No migration is needed. Deploy both builds together. Export drafts before rollback and restrict access to old endpoints that lack these checks.

## U74 · Editable blocks and rivers

Project snapshots can include [topologyData.environment](docs/开发设计文档/系统详细设计说明书.md). The existing JSONB columns store named areas and sparse rows. No schema change is required. An absent layer preserves the previous automatic background. Export a copy before downgrading because older clients omit this field on save. Run SnapshotEnvironmentTest and the [U74 browser round trip](../Frontend/e2e/README.md) against the matching jar.

## P04-C/D/E · PostgreSQL catalog and project data

U71 revises the Ganzhou bridge interchange. The catalog upgrade below replaces only the unchanged 26-segment system snapshot with its 39-segment successor. The original ID, name, category and entire JSONB value must match. The upgrade skips edited, private and deleted rows. Reload the template in the updated frontend to use the new layout. Existing projects and history keep their saved data. See [U71 regression](../Frontend/e2e/u71.mjs).

Deploy both applications together. The runtime reads PostgreSQL through Spring. [Seed files](scripts/catalog) are deployment inputs. Add a system profile there first, install it and refer to its stable profileId in scenes. A fresh database contains 49 sections, 12 assets with 22 variants, one settings row and no users. The scene trigger checks system writes for unknown or embedded profiles. Use PostgreSQL 14 or later for CREATE OR REPLACE TRIGGER.

Back up the existing database and rehearse on a restored copy. Finish the V2.7 ownership step below first if needed. From Backend, generate and inspect a new file. Select the application schema explicitly if outside public.

```powershell
node scripts/schema.mjs upgrade-catalog ../p04-catalog.sql
psql -X -w -v ON_ERROR_STOP=1 -d urbanmicro_recovery -f ../p04-catalog.sql
psql -X -w -d urbanmicro_recovery -c "SELECT category,count(*) FROM prj_template WHERE user_id IS NULL AND NOT is_deleted GROUP BY category"
```

Use psql autocommit for the enum extensions. Omit -1 for upgrade-catalog. The remaining changes run in a transaction. The former upgrade-sections alias now installs the full catalog. Exact matches to the nine original factory scenes retain their UUIDs and get reference-based snapshots. Edited or private rows are preserved. Review any name collisions and soft-deleted rows before cutover. Never mix the new database with an older client. Restore the matching backup separately to roll back, retaining post-backup writes for reconciliation.

Run node scripts/p04.mjs with PG_BIN and P01_JAR set for a disposable upgrade and recovery rehearsal. See [data inventory and Supabase migration](docs/Supabase迁移.md) for schema selection, restore and rollback.

## U37–U38 · Junction markings

Topology nodes accept optional `hideStraightGuides` and `junctionLines`. The [snapshot examples](docs/开发设计文档/系统详细设计说明书.md) describe node-relative coordinates and line types. Manual curves use `control`. Automatic turns also include `control2`, which requires `control`. The fields affect rendering only. Existing snapshots require no migration. Export a backup before rollback because U37 clients render cubic turns as quadratic curves. Run SnapshotMarkingTest and the [two-version browser test](../Frontend/e2e/u37.mjs).

## U29 · Partial lane markings

Lane restrictions accept an optional `markingRanges` array. Each entry uses `start` and `end` fractions along the original segment and a `type` of SOLID_WHITE, DASHED_WHITE or NONE. Ranges must be ordered, non-overlapping and contained in [0, 1]. See the [snapshot example](docs/开发设计文档/系统详细设计说明书.md). Existing JSONB snapshots need no migration. Keep an export before switching to older clients, which ignore partial markings.

## U06 · Directional signal steps

Each signal step in a snapshot can include `"movement":"THROUGH"` for straight and right turns or `"movement":"LEFT"` for left turns and permitted U-turns. Omitted values and `"ALL"` keep legacy lane-wide behavior. The API rejects other values. JSONB and history need no schema migration. Back up directional projects before rolling back a client. Older clients ignore these restrictions.

## Q02 · Install, recover and roll back

Use the [clean build steps](../Frontend/README.md) or the package checks below. The application does not run Flyway. Prepare PostgreSQL with PostGIS and uuid-ossp, matching client tools, a UTF-8 database, and a provisioning role with extension privileges. Run these examples from Backend with Node 22 and PowerShell 7.4+. Supply PGHOST, PGPORT, PGUSER and PGPASSFILE privately for PostgreSQL tools. Check the target and keep the runtime account separate from the provisioning role where possible. Review ownership and grant the required schema, table and sequence privileges.

### Empty database only

Keep the complete [scripts directory](scripts) together. The [generator](scripts/schema.mjs) reads [SQL files](scripts/sql), [catalog inputs](scripts/catalog) and historical baselines relative to its own location. The [database design](docs/开发设计文档/数据库设计文档.md) documents the contract. A deployment can omit the docs directory. Generate a new file, inspect it and run it once. Existing files are never overwritten.

Run `node --test scripts/schema.test.mjs` to verify the five CLI modes without a database. For a new private schema with PostGIS already installed, follow [init-private](docs/Supabase迁移.md). Both initialization modes use the same tables and catalog. Only init installs extensions. U77-C D115 requires no migration of existing installations.

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
node scripts/schema.mjs init ../init-v27.sql
# Review before applying to the empty urbanmicro database.
psql -X -w -v ON_ERROR_STOP=1 -1 -d urbanmicro -f ../init-v27.sql
psql -X -w -d urbanmicro -c "SELECT postgis_lib_version(), (SELECT count(*) FROM sys_user), (SELECT count(*) FROM prj_template WHERE user_id IS NULL)"
```

Expect zero users and 62 shared records (12 scenes, 49 system road sections and one settings row). Check both extensions, five application tables, all seven application triggers and the template owner foreign key. After setting the four runtime variables below, launch `java -jar target/urbanmicro-cad-backend-0.1.0.jar --spring.profiles.active=prod` from a clean directory with no local profile. Check /actuator/health for UP, verify that /api-docs is closed and perform the [browser checks](../Frontend/e2e/README.md). Keep access restricted until accounts and permissions are verified.

### Existing V2.6, backup and recovery

Stop writes, record versions, row counts, project history, template owners and active triggers. Protect backups as private data. Use unique output paths outside source control. Keep global roles, permissions, extension versions and operational settings separately. The following example uses the same server and roles for a separate recovery database. Run each step only after reviewing the previous result.

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$backup = Join-Path $BackupDirectory ("urbanmicro-" + [guid]::NewGuid() + ".dump")
pg_dump -w -Fc -f $backup urbanmicro
pg_restore --list $backup
createdb -w -T template0 urbanmicro_recovery
pg_restore -w --exit-on-error --single-transaction -d urbanmicro_recovery $backup
```

Set `$BackupDirectory` to an existing protected directory first. Verify a complete restore before migration. Compare all five tables including JSONB, IDs, owners and versions. Check extensions, role grants, triggers and sequences. Rehearse on the restored copy with restricted access.

Only if prj_template.user_id is absent **and every existing template is confirmed shareable**, generate `node scripts/schema.mjs upgrade-shared ../upgrade-v27.sql`, review it, then run `psql -X -w -v ON_ERROR_STOP=1 -1 -d urbanmicro_recovery -f ../upgrade-v27.sql`. For private rows, prepare a reviewed transaction that adds the column and maps owners before commit. Stop if ownership is unknown. Skip the change on V2.7. Verify the ON DELETE RESTRICT foreign key. The application retains legacy snapshot keys until the user saves a new version.

Run upgrade-catalog as described above. After validation, apply the approved changes during the write freeze or switch the JDBC URL to a verified, synchronized copy. Take a separate post-upgrade backup. Confirm login, history, a new snapshot with an incremented version, private template visibility and second-account denial on a test copy. Preserve the original database. When reverting across P04-C, switch both applications to the matching backup together. For schema rollback restore the pre-upgrade backup into another empty database. Reconcile later writes and verify compatibility before switching traffic. Both tested jars require V2.7 for template access. Never drop the ownership column in place.

### Fresh Compose option

The base file uses a plain PostgreSQL image and has no schema bootstrap. For a **new project and empty volume only**, set Q02_POSTGIS_IMAGE to a reviewed PostgreSQL 17 image supporting PostGIS, uuid-ossp and the standard initialization directory. Set Q02_INIT_SQL to the absolute path of the reviewed init file. Supply POSTGRES_PASSWORD, JWT_SECRET and CORS_ALLOWED_ORIGINS externally. Use a unique project name with free ports, restrict host port access and check font availability. The base file publishes the database and Redis ports. Run only on an isolated host with appropriate network controls.

```powershell
$compose = @('compose','-p','urbanmicro-fresh','-f','docker-compose.yml','-f','docker-compose.fresh.yml')
docker @compose config --quiet
docker @compose up -d db redis
docker @compose ps
# Verify database initialization, permissions and service health before starting app.
docker @compose up -d --build app
```

Keep both files and the same environment for subsequent management. Initialization runs only on a new volume. If interrupted, inspect the isolated volume before retrying. Never reuse this procedure to migrate an existing volume. For backup inside Compose, use `docker @compose exec -T db pg_dump -U urbanmicro -Fc -f /tmp/urbanmicro.dump urbanmicro` followed by `docker @compose cp db:/tmp/urbanmicro.dump $backup` with fresh paths and secure handling. Verify the copied archive, protect and retire temporary copies. Avoid piping a binary archive through text conversion.

Q02 exercised standalone prod and two Windows processes with prod,redis. The [HTTPS test](../Frontend/e2e/q02-proxy.mjs) uses Nginx, a temporary certificate, Redis 5 on loopback and a temporary PostgreSQL cluster. Follow the [test steps](../Frontend/e2e/README.md). Each process uses the same JWT_SECRET, SPRING_DATA_REDIS_HOST, SPRING_DATA_REDIS_PORT, SPRING_DATA_REDIS_PASSWORD and CORS_ALLOWED_ORIGINS for this run. The database is restored separately while Redis stays up. No application configuration files are changed.

The [export](../Frontend/e2e/stage-q02.ps1) includes Dockerfile and .dockerignore for both releases. The [override](docker-compose.fresh.yml) has a YAML contract test. On an isolated Linux Docker host verify both image builds, new-volume startup, PostgreSQL 17 with PostGIS, Redis 7, app health and PDF fonts. For a second app use the same project and settings with `docker @compose run -d --no-deps -p 127.0.0.1:18080:8080 app` after checking that port. Route the test proxy to both ports, check a token on both before and after logout, and keep a separate session as a control. Verify the target certificate chain, persistent volumes after restart, backup restore and rollback on separate copies. Record versions and recovery times. K01 remains blocked pending external evidence.

## K01 · Configuration and startup

Use JDK 21. Supply these settings at runtime through your environment or deployment secret store. Keep them out of source, shell history, build arguments and logs.

| Variable | Required value |
| --- | --- |
| `SPRING_DATASOURCE_URL` | PostgreSQL JDBC URL without embedded credentials. For an IPv4-only client use the provider's session pool endpoint and corresponding account. |
| `SPRING_DATASOURCE_USERNAME` | Database account |
| `SPRING_DATASOURCE_PASSWORD` | Nonblank database password |
| `JWT_SECRET` | An independently generated private signing key of at least 32 characters |

The application reports missing variable names before connecting. Optional settings include `SERVER_PORT`, `JWT_EXPIRES_MINUTES` and `CORS_ALLOWED_ORIGINS`. Set allowed origins for the deployed client.

Run `mvn.cmd spring-boot:run` from Backend after injecting the four settings. For a private development profile, copy [the example](application-local.yml.example) to `application-local.yml` next to `pom.xml`, fill only the ignored copy if needed, and run `mvn.cmd "-Dspring-boot.run.profiles=local" spring-boot:run`. An old file under `src/main/resources` is excluded. Transfer any needed settings privately and replace old defaults. Start from a fresh build directory to avoid stale resources in `target/classes`.

`prod` alone is for a single instance with an in-memory token blacklist. Restarting it loses revocations. For shared revocation across instances, activate `prod,redis` and configure the Redis endpoint. Supplying a host alone no longer activates the Redis client.

[Compose](docker-compose.yml) selects `prod,redis` and supplies the internal database URL and account. Set `POSTGRES_PASSWORD` for both db and app, plus `JWT_SECRET`. Run `docker compose config --quiet` to check interpolation without printing settings. An existing database volume needs a coordinated password change. Changing a container variable alone does not update the stored account. Manage PostGIS and schema provisioning separately.

### Package and verify

From a fresh Backend checkout or isolated copy containing `pom.xml`, `src/main`, `src/test`, `docker-compose.yml`, `docker-compose.fresh.yml`, `application-local.yml.example` and `scripts`, remove runtime overrides from the build environment. Use PowerShell to build and verify the package.

```powershell
mvn.cmd "-Dspring.profiles.active=test" package
./scripts/k01.ps1
```

The H2 profile is for tests only. [The archive check](scripts/k01.ps1) accepts an explicit jar path and checks both it and its `.original` against the two source configurations. To reproduce the exclusion test, place dummy local profiles and `.env` files under the isolated `src/main/resources` and stale local/test profiles under its `target/classes` before packaging. Do not copy real local settings. Keep Maven and Docker resource lists in sync when adding resources.

In an empty runtime directory with the four settings absent, `java -jar <absolute-jar-path> --spring.profiles.active=prod` must exit with all four names. Before deployment, confirm rotation of the exposed database credential and review any prior use of shared JWT or Compose defaults. Record only scope, date, result and a redacted reference. Replace affected signing keys and invalidate prior sessions where applicable. Roll back only to a verified clean package using the current external settings. Do not restore historical defaults, old build outputs or revoked credentials. K01 requires no schema migration. The [fresh database script](scripts/schema.mjs) no longer seeds an administrator. Provision accounts separately and review any previously seeded accounts.

To check `prod` with a disposable database, install the [PostgreSQL prerequisites](../Frontend/e2e/README.md) and use Node.js 22 to run `node scripts/k01.mjs` from Backend with `PG_BIN` and `P01_JAR` set. It expects the two repositories in their normal locations. It checks health, API docs access and seeding without using a private database. The Redis profile unit test checks bean wiring only. Use the Q02 HTTPS test for live shared revocation and verify the Compose deployment separately.

OpenAPI UI: `http://localhost:8080/swagger-ui.html`.

## P01 and P02 project integration

Use the verified package above. Follow the [browser test instructions](../Frontend/e2e/README.md) for the separate PostgreSQL check. The [launcher](scripts/p01.mjs) starts a private loopback cluster with PostGIS, initializes the schema without seed users and removes the temporary instance after the run.

Each successful PUT creates a new snapshot even if the scene is unchanged. GET by version never changes the project. POST restore takes a snapshot UUID and updates the project without inserting history. Keep the version trigger for restores. See [schema V2.7](docs/开发设计文档/数据库设计文档.md) for template ownership, upgrades and rollback. Review existing private template ownership before migration. No migration runs automatically against an existing database.

P02 adds `POST /api/projects/{id}/save-as` with a name and nested snapshot. It saves the current editor state, including unsaved edits, in a new project with independent history. The source must belong to the caller. Project names are limited to 100 characters and stay reserved after soft deletion. Project descriptions can use up to 1000 characters in `projectDescription`. The snapshot note `description` is limited to 200. Older clients can keep using the note for both fields.

See the [API example](docs/开发设计文档/系统详细设计说明书.md) and [P02 browser test](../Frontend/e2e/p02.mjs). Compact topology and rule JSON together may use 2,000,000 UTF-16 units. The full HTTP body limit is 2,100,000 bytes. Invalid references and field values return 400, ownership failures 404, duplicate names 409 and oversized bodies 413. No schema change is required. Deploy the backend first. Back up both project tables before reverting the pair of applications, since earlier versions lack save-as and separate long project descriptions.

## E03 evaluation reports

Use the [request example](docs/开发设计文档/系统详细设计说明书.md) with matching project version and five-second window. Both generate and export require the saved simulation options including runtime, one complete row per physical lane, segment and signal metrics, a screenshot and version 1 trajectory data. The editor can download CSV locally. PDF export archives that window's samples, parameters, metrics and image in the existing JSONB columns. U77-D validates references and recomputes signal grades in the write transaction. Historical downloads still read stored data without checking the current topology. No backfill or DDL is needed. A stale version returns 409. Check the report list before repeating a request if a response was lost. Keep the report JSON fields within 2,000,000 characters and the entire request within 2,100,000 bytes.

Install a Chinese font available for embedding on the host. Windows checks SimHei and Microsoft YaHei. Linux can mount `/app/fonts/SimHei.ttf` or `/app/fonts/NotoSansCJK-Regular.ttc` (SC face 2) and restart. A missing Chinese font fails windowed PDF export. Do not commit private font files. Run [the browser test](../Frontend/e2e/e03.mjs) with an isolated jar built from this revision. Deploy the server first and revert the editor first. Existing reports stay in place, though older binaries cannot render the new fields correctly.
