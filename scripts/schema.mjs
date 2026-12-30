import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

// Keep the deployment SQL and the design's tested DDL in one place.
const design = readFileSync(new URL('../docs/开发设计文档/数据库设计文档.md', import.meta.url), 'utf8')
const section = design.slice(design.indexOf('## 7. 完整建库脚本'))
const start = section.indexOf('CREATE EXTENSION IF NOT EXISTS postgis;')
const seed = section.indexOf('-- 6. 初始化数据', start)
const end = section.indexOf('-- 建库脚本结束', seed)
export const ddl = section.slice(start, seed)
export const init = section.slice(start, end)
export const sections = init.slice(init.indexOf('-- P04-A 系统横断面。'), init.indexOf('-- P04-A 系统横断面结束'))
if (!sections.includes('INSERT INTO prj_template') || !sections.includes('uq_template_system_section')) {
  throw Error('Missing P04-A road sections')
}
// PostgreSQL must commit the enum extension before the first use of the new value.
export const upgradeSections = "ALTER TYPE enum_template_category ADD VALUE IF NOT EXISTS 'ROAD_SECTION';\nBEGIN;\n" + sections + 'COMMIT;'
export const upgrade = design.match(/^ALTER TABLE prj_template ADD COLUMN user_id [^;]+;/m)?.[0]
if (start < 0 || seed <= start || end <= seed || !ddl.includes('CREATE TRIGGER trg_project_version_increment')
    || /INSERT\s+INTO/i.test(ddl) || /INSERT\s+INTO\s+sys_user/i.test(init)
    || !init.includes('INSERT INTO prj_template') || !upgrade?.includes('REFERENCES sys_user(id) ON DELETE RESTRICT')) {
  throw Error('Expected V2.7 DDL, templates without users and V2.6 upgrade')
}

// Only generate reviewable files. No database connection or implicit migration.
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [, , mode, path] = process.argv
  const scripts = new Map([['init', init], ['upgrade-shared', upgrade], ['upgrade-sections', upgradeSections]])
  if (!scripts.has(mode) || !path) {
    throw Error('Usage: node scripts/schema.mjs <init|upgrade-shared|upgrade-sections> <new-file.sql>')
  }
  writeFileSync(path, scripts.get(mode) + '\n', { flag: 'wx' })
}
