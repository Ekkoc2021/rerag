// Fail CI if the Java package misses a chunk or carries stale assets from an incremental build.
import { execFileSync } from 'node:child_process'
import { readdirSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'
const target = fileURLToPath(new URL('../../rerag-app/rerag-boot/target/', import.meta.url))
const jars = readdirSync(target).filter((name) => /^rerag-boot-.*\.jar$/.test(name))
assert.equal(jars.length, 1, 'Build the Spring Boot JAR first')
const command = process.env.JAVA_HOME
  ? join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'jar.exe' : 'jar')
  : 'jar'
const paths = execFileSync(command, ['tf', join(target, jars[0])], { encoding: 'utf8' }).split(/\r?\n/)
const root = 'BOOT-INF/classes/static/admin/'
const actual = paths
  .filter((name) => name.startsWith(root) && !name.endsWith('/'))
  .map((name) => name.slice(root.length))
  .sort()
const expected = [
  'index.html',
  ...readdirSync(new URL('../dist/assets/', import.meta.url)).map((name) => 'assets/' + name),
].sort()
assert.deepEqual(actual, expected)
for (const file of actual) assert.match(file, /^(index\.html|assets\/[A-Za-z0-9_-]+\.(js|css|svg))$/)
console.log('Verified admin bundle entries:', actual.length)
