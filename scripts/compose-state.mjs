import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { createReadStream } from 'node:fs'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'

const [action, project, label] = process.argv.slice(2)
assert.ok(['backup', 'restore'].includes(action) && /^bizagent(?:-[a-z0-9-]{1,32})?$/.test(project ?? '')
  && /^[a-z0-9][a-z0-9-]{0,42}$/.test(label ?? ''), 'Usage: node scripts/compose-state.mjs backup|restore bizagent-<project> <backup-label>')
const archiveRoot = path.resolve('local-data/compose-backups', label)
const dataVolumes = new Set(['mysql-data', 'documents', 'vectors', 'broker-data', 'traces'])
const image = 'alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f'

function docker(args, permitAbsent = false) {
  const result = spawnSync('docker', args, { encoding: 'utf8', windowsHide: true, timeout: 180_000 })
  if (result.error || result.status !== 0 && !permitAbsent) throw new Error(`Docker ${args[0]} failed`)
  return result.status === 0 ? result.stdout.trim() : null
}

const filter = `label=com.docker.compose.project=${project}`
const containerIds = docker(['ps', '-q', '--filter', filter])
assert.equal(containerIds, '', 'Stop this Compose project before copying any state volume.')
const listedVolumes = docker(['volume', 'ls', '--filter', filter, '--format', '{{.Name}}']).split(/\r?\n/).filter(Boolean)
const bind = `type=bind,source=${archiveRoot},target=/backup${action === 'restore' ? ',readonly' : ''}`

async function hash(filename) {
  const digest = createHash('sha256')
  for await (const chunk of createReadStream(path.join(archiveRoot, filename))) digest.update(chunk)
  return digest.digest('hex')
}

function archive(volume, file, restore) {
  const source = `type=volume,source=${volume},target=/state${restore ? '' : ',readonly'}`
  docker(['run', '--rm', '--network', 'none', '--mount', bind, '--mount', source, image,
    'tar', restore ? '-xzpf' : '-czf', `/backup/${file}`, '-C', '/state', ...(restore ? [] : ['.'])])
}

if (action === 'backup') {
  assert.ok(listedVolumes.length && listedVolumes.includes(`${project}_mysql-data`), 'No matching MySQL volume.')
  await mkdir(path.dirname(archiveRoot), { recursive: true })
  await mkdir(archiveRoot)
  const volumes = []
  for (const volume of listedVolumes) {
    const suffix = docker(['volume', 'inspect', volume, '--format', '{{ index .Labels "com.docker.compose.volume" }}'])
    assert.ok(dataVolumes.has(suffix) && volume === `${project}_${suffix}`, 'Unexpected volume identity.')
    const file = `${suffix}.tgz`
    archive(volume, file, false)
    volumes.push({ suffix, file, sha256: await hash(file) })
  }
  await writeFile(path.join(archiveRoot, 'manifest.json'), JSON.stringify({ source: project, createdAt: new Date().toISOString(), volumes }, null, 2), { flag: 'wx' })
  console.log(JSON.stringify({ backup: label, volumes: volumes.map(value => value.suffix) }))
} else {
  assert.ok(!listedVolumes.length && !docker(['ps', '-aq', '--filter', filter]), 'Restore requires a fresh Compose project.')
  const manifest = JSON.parse(await readFile(path.join(archiveRoot, 'manifest.json'), 'utf8'))
  assert.notEqual(manifest.source, project, 'Restore target must differ from the source project.')
  assert.ok(manifest.volumes.some(value => value.suffix === 'mysql-data'))
  const seen = new Set()
  for (const item of manifest.volumes) {
    assert.ok(dataVolumes.has(item.suffix) && !seen.has(item.suffix) && item.file === `${item.suffix}.tgz`)
    seen.add(item.suffix)
    assert.equal(await hash(item.file), item.sha256, 'Backup checksum mismatch.')
    assert.equal(docker(['volume', 'inspect', `${project}_${item.suffix}`], true), null, 'Restore target volume already exists.')
  }
  for (const item of manifest.volumes) {
    const name = `${project}_${item.suffix}`
    docker(['volume', 'create', '--label', `com.docker.compose.project=${project}`,
      '--label', `com.docker.compose.volume=${item.suffix}`, name])
    archive(name, item.file, true)
  }
  console.log(JSON.stringify({ restoredProject: project, volumes: [...seen] }))
}
