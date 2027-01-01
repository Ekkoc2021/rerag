import { mkdirSync, mkdtempSync, realpathSync, rmSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { root } from '../../../scripts/academy/runtime.mjs'

// Test entry points run in their own process. The browser and JVM inherit these
// paths, while the user's shell and the personal .m2/academy folder stay untouched.
export function useProjectTemp() {
  const base = join(realpathSync(root), '.m2', 'academy-tests')
  mkdirSync(base, { recursive: true })
  if (realpathSync(base) !== base) throw new Error('Unexpected test directory link: ' + base)
  const work = mkdtempSync(join(base, 'run-'))
  for (const key of ['TEMP', 'TMP', 'TMPDIR']) process.env[key] = work
  process.once('exit', () => {
    if (dirname(work) === base && realpathSync(work) === work) {
      rmSync(work, { recursive: true, force: true, maxRetries: 3 })
    }
  })
  return work
}
