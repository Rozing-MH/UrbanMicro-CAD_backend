# P04-C/D/E、U78–U81 · 业务数据清单与 Supabase 迁移

2027-01-02 · 本工作区开发默认使用[U84 云端入口](U84云端启动.md)。双击启动及 IDEA 共用专用角色和已迁入的业务库。无需再次执行迁移或初始化。

2027-01-02 · [U83 云端手测](U83云端手测连接.md)通过 6543 事务池连接已迁入的 urbanmicro。该入口只供应用手测，不用于迁移。5432 仍受阻，保留原迁移连接要求。

2027-01-02 · **[U82 已完成云端五表迁入](U82五表迁入云端.md)**。管理人将本次范围限定为传数及核对。目标 urbanmicro 已有 67 行，不得重复执行下方初始化或还原示例。旧 public 保留，应用未切换。以下预检状态为历史记录。

2027-01-02 · **[U81-B 迁移预检已启动](U81回退与迁移前检查.md)**。目标仅查目录。直连及会话池 TLS 受阻，本机 ICU 还原通过。独立恢复与 D123 复测通过后再排期。下文导入步骤尚未放行。

2027-01-02 · **先查 [U81-B 回退分支和放行条件](U81回退与迁移前检查.md)。** D124 已在未补枚举的旧库副本复测。正式业务回退使用配套应用和最新的 urbanmicro。已在本机验证切换后新增写入随整套业务数据回迁。未连接云端，正式窗口尚未放行。下方各条保留历史结果。

2027-01-02 · **U81-B [加密备份和本机恢复](U81加密备份与恢复实测.md)已实测。** 旧五表 20 行摘要与定义一致。旧枚举缺两种新版分类，当前应用直连旧库会触发 D124，不将旧 public 作为新版应用的回退库。保留密文和本机密钥。正式增量、应用回退路径和验收仍待确认。未写入或切换云端。

2027-01-02 · **U81-B [旧五表只读核查](U81旧五表只读核查.md)完成。** 20 行、5 条内部外键、6 个业务触发器，工程空间字段依赖 PostGIS。D123 仍在。未导出、写入或切换。下一步另获授权后备份并在隔离库验证恢复。

2027-01-02 · **[U81-B](U81既有业务保护与独立恢复.md) 已确认本地替代云端旧数据，不合并。** 旧 public 五表属于早期版本，无手动备份。另获授权后先核查并创建本地加密备份，在本机隔离库验证恢复。正式迁移要求零丢失、恢复不超过 2 小时，停写窗口另定。迁移成功后原库和备份至少保留 30 天。当前不操作云端，禁止用下方源库示例覆盖目标。

2027-01-02 · U80 [隔离降版与回退](U80隔离降版演练.md)通过。PostgreSQL 18.4 / PostGIS 3.6.2 到本机 17.6 / 3.5.0，保留 public 同名对照，单独导入 urbanmicro。未核验托管 3.3.7，未连接云端。下一步另获授权后先核验目标既有业务备份及恢复。以下恢复、权限和切换操作仍不得用于当前目标。

2027-01-02 · U79 [目标只读核查](U79目标只读核查.md)已完成。PostgreSQL 17.6、PostGIS 3.3.7，主库数据盘可用约 1.68 GiB。public 已有同名五表且在 Data API 暴露列表内，urbanmicro 未建且未列入。平台备份 0 条，PITR 关闭。下文安装、恢复及切换命令不适用于当前只读阶段。后续在匹配版本的隔离环境演练，目标既有数据另需经授权备份并验证恢复。未向云端写入或切换。

2027-01-02 · U78 [本地源库盘点、恢复与回退](U78本地迁移演练.md)通过。原库已使用 urbanmicro，PostGIS 位于 extensions，独立 schema 可在同版本新库恢复。实际模板为旧目录版本，3 条 CUSTOM 的 user_id 均为空。迁移时保留原值，目录更新另行验证。下一阶段先取得目标只读核查授权。以下出厂目录和升级说明供对照。

2026-12-31。本地 PostgreSQL 18.4、PostGIS 3.6.2 已演练。用户已有的 Supabase 项目尚未连接，须先核对版本、扩展、权限和现有对象，决定切换窗口。

U77-C 第五批 · 部署时保留完整的 [scripts](../scripts)，包括 [SQL 文件](../scripts/sql)、目录数据和历史基线。当前生成器无需设计文档，不连接数据库。已有库无需为本次重构执行 SQL。若需从旧版升级，先按 [README](../README.md) 在备份副本核对归属，再执行目录升级。upgrade-sections 是 upgrade-catalog 的旧名，二者都不能用 -1。私有 schema 初始化仍需预装 PostGIS，遇同名 schema 停止。

## 数据归属

| 数据 | PostgreSQL 与访问方式 |
| --- | --- |
| 登录与归属 | sys_user 存本应用账号。由后端认证，浏览器只保存登录令牌。已有 Supabase Auth 账号不自动合并。 |
| 系统断面 | prj_template 中 49 条 ROAD_SECTION，user_id 为空。GET /api/templates?category=ROAD_SECTION 返回完整断面，profile.id 唯一且稳定。 |
| 系统样例 | 同表 12 条，合计 22 个变体。GET /api/templates 返回可见清单，GET /api/templates/{id} 取变体、线位、高程、信控、车道连接和车流。按 profileId 解析断面，再生成车道与半边。 |
| 系统预设 | 同表一条 SYSTEM_CONFIG，按分类读取。含车辆规格和配比、IDM、MOBIL、发车量、时长、随机种子、信号初值、限速与示意岸线。 |
| 个人模板 | 同表按非空 user_id 隔离。仅凭 CUSTOM 无法判定个人归属。系统样例只能引用系统断面。 |
| 工程与历史 | prj_project 与 prj_snapshot 保存完整断面、路网、规则、OD、车型配比与 ruleData.simulation。保存、另存和旧版恢复均沿用工程版本机制。旧工程缺少仿真参数时使用库内预设。 |
| 评估与轨迹 | rpt_evaluation_report 按工程与版本归档。用户选择「导出 PDF 并归档」时写入所选完整 5 秒窗的指标、截图和 flight_line_data，含轨迹采样、统计与参数。旧记录没有轨迹时仍可下载已有报告。 |

编辑中未保存的操作、逐帧播放缓存、撤销栈和导出文件不作为数据库记录。普通 CSV 下载不会自动归档。沿用 2,100,000 字节请求上限和 2,000,000 字符报告 JSON 限制，超限须缩减数据后重试。高密度长时间全量轨迹另需分批存储设计。

## 更新模板

U77-C 第四批 D114 在 SYSTEM_CONFIG 增加 [roadEditing](开发设计文档/系统详细设计说明书.md)。无需改表。在备份副本执行 upgrade-catalog 两次，检查仅补齐 D113 前后两代完整出厂预设，校验 UUID、类别、名称、系统归属、未删除及完整 JSONB。脚本保留两代输入指纹，后续改出厂字段前另存基线。已改预设含自选默认断面时保持原文，缺整个对象用旧行为，勿只填个别键。对照 [P04](../scripts/p04.mjs) 及[实库编辑](../../Frontend/e2e/u77c-editing.mjs)验证个人行、工程、历史和编辑阈值。回退按下段恢复备份并重开编辑器，旧客户端忽略新键。

U77-C 第三批 D113 不改表。备份后在副本验证 SYSTEM_CONFIG 仅原版行补 defaultProfileId。自定义旧预设缺键时仍从系统断面读取 default-2lane。若要调整默认值，先登记有效系统断面，再显式引用 profile.id。保留本版预设输入以供后续升级比对，勿重算旧指纹覆盖改动。检查 [P04](../scripts/p04.mjs) 和[目录复测](../../Frontend/e2e/u77c-catalog.mjs)。恢复备份后重新打开编辑器以丢弃会话版本。回退先停写并保留新增数据，在隔离库恢复备份后核对工程、历史和个人行，再切回配套应用。

U77-C 第二批 D112 在插入缺失断面后补齐 ramp-1lane、ramp-2lane 的 ramp 和 viaduct-approach 的 junctionGuides。数量仍为 49。升级仅匹配原版 UUID、行名、类别及完整 JSONB 的有效系统行。后续改动这三行前保留本版输入，勿直接替换旧指纹。改过的系统断面、个人模板、工程和历史保留原值。在备份副本运行两遍 upgrade-catalog，用 [P04](../scripts/p04.mjs) 和[断面回归](../../Frontend/e2e/u77c-sections.mjs)核对旧版和改过的行。回退时停写、另存增量，在新库恢复升级前备份并核对后切回配套应用。旧客户端无法按新字段渲染个人副本。

U77-C 随 upgrade-catalog 在 U71 之后执行。[目录脚本](../scripts/catalog.mjs)对两桥升级前出厂数据核对固定指纹，再用 UUID、名称、类别、完整 JSONB、系统归属及未删除条件原位追加 sceneSettings。后续变更两桥原始几何或元数据前，保存本次基线输入，避免旧值匹配失效。已改系统行、个人模板、SYSTEM_CONFIG、工程和历史不由本次更新改写。旧版河道预设仍在原处，模板解析时才展开。按 [P04](../scripts/p04.mjs) 在副本验证升级两次、恢复前后数据及 [旧档和个人模板](../../Frontend/e2e/u77c.mjs)。回退先停写并另存增量，在新库恢复切换前备份、核对两桥与历史后切回配套应用。旧客户端不保留新字段。

U71 跟随 upgrade-catalog 安装。仅当赣州新世纪大桥系统行的 UUID、名称、类别和完整 JSONB 与 [P04 出厂版本](../scripts/legacy-century.json)一致且未删除时，原位更新为 [39 段新版](../scripts/catalog/century-2.json)。保留自定义内容、用户模板和所有工程历史。重复升级不再改写。按 [README](../README.md) 备份并在副本验证，回退使用配套备份。升级后重新加载样例验收，旧工程仍使用原始线位。

1. 在[后端部署目录](../scripts/catalog)先登记断面。固定模板 UUID 与 profile.id，检查方向、宽度、车道类型、进口转向及匝道接合属性。新样例在清单和变体中仅写 profileId。前端无需同步一份数据。
2. 运行 [SQL 生成器](../scripts/schema.mjs) 和 [P04 回归](../scripts/p04.mjs)。生成器与系统样例写入触发器拒绝内嵌或未登记断面。数据库管理员先安装断面，再写样例。删除断面前核查引用。如断面被停用，重新加载关联样例会报错，当前工程保持不变。
3. 新库用 init，已有库按 [README](../README.md) 先备份、核对归属、在副本上执行 upgrade-catalog。枚举扩展单独提交，升级文件禁止套外层单事务。legacy-scenes.sql 仅在迁移中识别原始九条数据。原样匹配才转换，保留 UUID、个人模板和历史。重复安装跳过已有键，修改已发布模板应另写带旧值条件的迁移，先确认库内编辑。刷新后重新加载样例查验。

## 已有云项目的迁移步骤

以下仅供未来另行批准的迁移窗口使用。先取得 U81-B 目标独立恢复证据，核对 D123、最终增量和回退边界。第 4 步跳过属主和授权，只用于本地源库的 urbanmicro 迁移。目标既有业务恢复须单独核验原权限和依赖。

1. 先在本地或独立演练项目操作。确认项目、数据库名、PostgreSQL 主版本、空闲容量和回退备份。检查扩展及命名空间。若目标低于源库主版本，不直接跨版本恢复，先在与目标同版本的空库验证 DDL 与数据转换。

   ```sql
   SELECT current_database(), current_user, version();
   SELECT extname, extversion, extnamespace::regnamespace FROM pg_extension;
   SELECT to_regnamespace('urbanmicro'), to_regnamespace('extensions');
   ```

2. 使用 [Supabase 数据库连接说明](https://supabase.com/docs/guides/database/connecting-to-postgres) 中的直连信息。仅 IPv4 环境核对会话池连接，迁移不用事务池。使用 TLS、可信 CA 和 verify-full。凭据放入私有连接配置或密钥管理，禁止写入前端或提交。已有业务、auth 和 storage 保持原样。
3. 本方案要求独立 urbanmicro schema，预装 [PostGIS](https://supabase.com/docs/guides/database/extensions/postgis)，演练使用 extensions。已有扩展位置不同时先调整并验证 search_path，保留原扩展。若 urbanmicro 已存在，停止导入并制定单独的合并映射。按 [Data API 权限说明](https://supabase.com/docs/guides/database/hardening-data-api) 将业务 schema 排除在暴露列表外，检查 PUBLIC、anon、authenticated 及默认授权。使用专用应用角色，授予必要的 schema USAGE、表读写及函数执行权限。
4. **迁移本地数据**时停写、备份双方，并在独立副本恢复验证。下方命令仅适用于已隔离到 urbanmicro 的源库。若旧库在 public，先在副本中盘点五表及关联枚举、序列、索引、函数和触发器，迁入独立 schema 后复查函数搜索路径与归属。禁止直接导入整个 public。预先设置只指向已确认目标的本地 libpq 服务名及新的受保护备份路径。

   ```powershell
   $ErrorActionPreference = 'Stop'
   $PSNativeCommandUseErrorActionPreference = $true
   $backup = Join-Path $BackupDirectory ("urbanmicro-" + [guid]::NewGuid() + ".dump")
   pg_dump -w -Fc --schema=urbanmicro --no-owner --no-acl --dbname=service=urban_source -f $backup
   pg_restore --list $backup
   # 先审阅对象列表，确认目标中不存在 urbanmicro。
   pg_restore -w --exit-on-error --single-transaction --no-owner --no-acl --dbname=service=urban_trial $backup
   ```

5. **仅需空白安装**时，另选 init-private。先审阅文件，再在没有 urbanmicro 的目标以单事务运行。此路径与上述整 schema 恢复二选一。两条路径均须核验并重新授予运行角色权限。

   ```powershell
   node scripts/schema.mjs init-private ../private-new.sql
   psql -X -w -v ON_ERROR_STOP=1 -1 -d service=urban_trial -f ../private-new.sql
   ```

6. 复核五表行数、UUID、版本、模板归属、七个触发器和 JSONB 内容。确认无关表未改。让后端 JDBC 连接选择 currentSchema=urbanmicro,extensions，并验证连接初始搜索路径。复测原账号登录、新账号隔离、断面、两桥、历史、仿真和报告。通过后再安排正式停写、最终同步及切换。
7. 保留切换前的应用、原库及备份。异常时先停写并确定最后提交。按[回退分支](U81回退与迁移前检查.md)区分开放新写入前后。已有新提交时先将最新业务数据恢复到新库，核对全量和增量，获准后恢复单侧写入。避免覆盖已有云库或回滚整个共享项目。
