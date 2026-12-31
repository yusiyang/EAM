import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const sourceDir = path.join(root, 'public', 'er-drawio')
const target = path.join(root, 'public', 'er-object-index.json')

function normalizeName(value) {
  return String(value || '').trim().replace(/^@+/, '').replace(/\s+/g, '')
}

const objects = {}
for (const file of fs.readdirSync(sourceDir).filter((name) => name.endsWith('.svg')).sort()) {
  const topic = file.replace(/\.svg$/i, '')
  const svg = fs.readFileSync(path.join(sourceDir, file), 'utf8')
  for (const match of svg.matchAll(/data-cell-id="(bo_[^"]+)"/g)) {
    const nodeId = match[1]
    const name = normalizeName(nodeId.replace(/^bo_/, ''))
    if (!name) continue
    const entries = objects[name] || (objects[name] = [])
    if (!entries.some((entry) => entry.topic === topic && entry.nodeId === nodeId)) {
      entries.push({ topic, nodeId })
    }
  }
}

for (const entries of Object.values(objects)) {
  entries.sort((a, b) =>
    Number(a.nodeId.startsWith('bo_@')) - Number(b.nodeId.startsWith('bo_@'))
    || a.topic.localeCompare(b.topic, 'zh-CN')
    || a.nodeId.localeCompare(b.nodeId, 'zh-CN'))
}

const sorted = Object.fromEntries(
  Object.entries(objects).sort(([a], [b]) => a.localeCompare(b, 'zh-CN')),
)
fs.writeFileSync(target, `${JSON.stringify({ objects: sorted })}\n`)
console.log(`Generated ${target} (${Object.keys(sorted).length} objects)`)
