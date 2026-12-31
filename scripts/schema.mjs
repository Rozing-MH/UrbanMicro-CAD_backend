import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { sections, scenes, upgradeCatalog } from './catalog.mjs'
export { sections, scenes, upgradeCatalog }

// Keep the deployment SQL and the design's tested DDL in one place.
const design = readFileSync(new URL('../docs/开发设计文档/数据库设计文档.md', import.meta.url), 'utf8')
const section = design.slice(design.indexOf('## 7. 完整建库脚本'))
const start = section.indexOf('CREATE EXTENSION IF NOT EXISTS postgis;')
const seed = section.indexOf('-- 6. 初始化数据', start)
const end = section.indexOf('-- 建库脚本结束', seed)
export const ddl = section.slice(start, seed)
export const init = ddl + sections + scenes
// Fresh private schema only. Leave existing Supabase schemas and extension ownership untouched.
export const privateInit = `CREATE SCHEMA urbanmicro;
REVOKE ALL ON SCHEMA urbanmicro FROM PUBLIC;
SET LOCAL search_path=urbanmicro,extensions,public;
` + init.replace(/^CREATE EXTENSION .*;$/gm,'')
// Historical CLI alias. Always upgrade the catalog and its references together.
export const upgradeSections = upgradeCatalog
export const upgrade = design.match(/^ALTER TABLE prj_template ADD COLUMN user_id [^;]+;/m)?.[0]
if (start < 0 || seed <= start || end <= seed || !ddl.includes('CREATE TRIGGER trg_project_version_increment')
    || /INSERT\s+INTO/i.test(ddl) || /INSERT\s+INTO\s+sys_user/i.test(init)
    || !init.includes('INSERT INTO prj_template') || !upgrade?.includes('REFERENCES sys_user(id) ON DELETE RESTRICT')) {
  throw Error('Expected V2.7 DDL, templates without users and V2.6 upgrade')
}

// Only generate reviewable files. No database connection or implicit migration.
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [, , mode, path] = process.argv
  const scripts = new Map([['init', init], ['init-private', privateInit], ['upgrade-shared', upgrade], ['upgrade-sections', upgradeSections], ['upgrade-catalog', upgradeCatalog]])
  if (!scripts.has(mode) || !path) {
    throw Error('Usage: node scripts/schema.mjs <init|init-private|upgrade-shared|upgrade-catalog|upgrade-sections> <new-file.sql>')
  }
  writeFileSync(path, scripts.get(mode) + '\n', { flag: 'wx' })
}
