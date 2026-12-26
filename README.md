# UrbanMicro-CAD Backend

Spring Boot backend for UrbanMicro-CAD.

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

From a fresh Backend checkout or isolated copy containing `pom.xml`, `src/main`, `src/test`, `docker-compose.yml`, `application-local.yml.example` and `scripts`, remove runtime overrides from the build environment. Use PowerShell to build and verify the package.

```powershell
mvn.cmd "-Dspring.profiles.active=test" package
./scripts/k01.ps1
```

The H2 profile is for tests only. [The archive check](scripts/k01.ps1) accepts an explicit jar path and checks both it and its `.original` against the two source configurations. To reproduce the exclusion test, place dummy local profiles and `.env` files under the isolated `src/main/resources` and stale local/test profiles under its `target/classes` before packaging. Do not copy real local settings. Keep Maven and Docker resource lists in sync when adding resources.

In an empty runtime directory with the four settings absent, `java -jar <absolute-jar-path> --spring.profiles.active=prod` must exit with all four names. Before deployment, confirm rotation of the exposed database credential and review any prior use of shared JWT or Compose defaults. Record only scope, date, result and a redacted reference. Replace affected signing keys and invalidate prior sessions where applicable. Roll back only to a verified clean package using the current external settings. Do not restore historical defaults, old build outputs or revoked credentials. K01 requires no schema migration. The [fresh database script](docs/开发设计文档/数据库设计文档.md) no longer seeds an administrator. Provision accounts separately and review any previously seeded accounts.

To check `prod` with a disposable database, install the [PostgreSQL prerequisites](../Frontend/e2e/README.md) and use Node.js 22 to run `node scripts/k01.mjs` from Backend with `PG_BIN` and `P01_JAR` set. It expects the two repositories in their normal locations. It checks health, API docs access and seeding without using a private database. The Redis profile test checks bean wiring only. Verify the live Redis service and Compose deployment separately.

OpenAPI UI: `http://localhost:8080/swagger-ui.html`.

## P01 and P02 project integration

Use the verified package above. Follow the [browser test instructions](../Frontend/e2e/README.md) for the separate PostgreSQL check. The [launcher](scripts/p01.mjs) starts a private loopback cluster with PostGIS, initializes the schema without seed users and removes the temporary instance after the run.

Each successful PUT creates a new snapshot even if the scene is unchanged. GET by version never changes the project. POST restore takes a snapshot UUID and updates the project without inserting history. Keep the version trigger for restores. See [schema V2.7](docs/开发设计文档/数据库设计文档.md) for template ownership, upgrades and rollback. Review existing private template ownership before migration. No migration runs automatically against an existing database.

P02 adds `POST /api/projects/{id}/save-as` with a name and nested snapshot. It saves the current editor state, including unsaved edits, in a new project with independent history. The source must belong to the caller. Project names are limited to 100 characters and stay reserved after soft deletion. Project descriptions can use up to 1000 characters in `projectDescription`. The snapshot note `description` is limited to 200. Older clients can keep using the note for both fields.

See the [API example](docs/开发设计文档/系统详细设计说明书.md) and [P02 browser test](../Frontend/e2e/p02.mjs). Compact topology and rule JSON together may use 2,000,000 UTF-16 units. The full HTTP body limit is 2,100,000 bytes. Invalid references and field values return 400, ownership failures 404, duplicate names 409 and oversized bodies 413. No schema change is required. Deploy the backend first. Back up both project tables before reverting the pair of applications, since earlier versions lack save-as and separate long project descriptions.

## E03 evaluation reports

Use the [request example](docs/开发设计文档/系统详细设计说明书.md) with matching project version and five-second window. The editor downloads trajectories locally and archives the metrics and JPEG in existing JSONB columns. POST export is transactional. A stale version returns 409. Check the report list before repeating a request if a response was lost. Keep the report JSON fields within 2,000,000 characters and the entire request within 2,100,000 bytes.

Install a Chinese font available for embedding on the host. Windows checks SimHei and Microsoft YaHei. Linux can mount `/app/fonts/SimHei.ttf` or `/app/fonts/NotoSansCJK-Regular.ttc` (SC face 2) and restart. A missing Chinese font fails windowed PDF export. Do not commit private font files. Run [the browser test](../Frontend/e2e/e03.mjs) with an isolated jar built from this revision. Deploy the server first and revert the editor first. Existing reports stay in place, though older binaries cannot render the new fields correctly.
