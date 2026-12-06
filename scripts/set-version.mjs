#!/usr/bin/env node
// Writes one version into every manifest, so the desktop app (Cargo workspace version) and the
// Android app (which reads the root package.json) carry the release's name.
//   node scripts/set-version.mjs 0.1.0-alpha.1 [--bump-build]
// --bump-build also raises `build` in the root package.json: Android's versionCode.
import { readFileSync, writeFileSync } from 'node:fs'

const [version, flag] = process.argv.slice(2)
if (!/^\d+\.\d+\.\d+(-(alpha|beta)\.\d+)?$/.test(version ?? '')) throw new Error(`Invalid version '${version}'.`)

const edit = (path, change) => writeFileSync(path, change(readFileSync(path, 'utf8')))
// Fails loudly when a manifest no longer has the line, rather than releasing a stale version.
const replace = (text, pattern, value, path) => {
  if (!pattern.test(text)) throw new Error(`${path}: nothing matches ${pattern}`)
  return text.replace(pattern, value)
}

edit('package.json', (text) => {
  const p = JSON.parse(text)
  return JSON.stringify({ ...p, version, build: p.build + (flag === '--bump-build' ? 1 : 0) }, null, 2) + '\n'
})
edit('Cargo.toml', (t) => replace(t, /(\[workspace\.package\]\nversion = ")[^"]*/, `$1${version}`, 'Cargo.toml'))
// Every workspace crate shares the workspace version; registry crates have a `source` line, ours do not.
const members = [...readFileSync('Cargo.lock', 'utf8').matchAll(/\[\[package\]\]\nname = "([^"]+)"\nversion = "[^"]*"\n(?!source)/g)]
if (!members.some((m) => m[1] === 'relay-core')) throw new Error('Cargo.lock: no workspace crates found')
edit('Cargo.lock', (t) => t.replace(/(\[\[package\]\]\nname = "[^"]+"\nversion = ")[^"]*("\n(?!source))/g, `$1${version}$2`))
console.log(`version ${version}, build ${JSON.parse(readFileSync('package.json', 'utf8')).build}, ${members.length} crates`)
