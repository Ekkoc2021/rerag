// Uses the project's Maven cache. Does not download dependencies or open a socket.
import { existsSync, readdirSync } from 'node:fs'
import { homedir } from 'node:os'
import { delimiter, join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { findJava, root } from './runtime.mjs'

const java = findJava()
if (!java) throw Error('需要 JDK 21。可设置 RERAG_JAVA_HOME 指向 JDK 目录。')
const repositories = [process.env.RERAG_MAVEN_REPO, join(root, '.m2/repository'), join(homedir(), '.m2/repository')].filter(Boolean)
function artifact(path, name, compatible) {
  for (const base of repositories) {
    const dir = join(base, path, name)
    if (!existsSync(dir)) continue
    for (const version of readdirSync(dir).filter(v => compatible.test(v)).sort((a,b) => b.localeCompare(a, 'en', {numeric:true}))) {
      const file = join(dir, version, name + '-' + version + '.jar')
      if (existsSync(file)) return file
    }
  }
  throw Error('缺少 ' + name + '。先按项目说明构建后端或设置 RERAG_MAVEN_REPO 指向 Maven 仓库。')
}

const cp = [
  artifact('org/apache/kafka', 'kafka-clients', /^3\.9\.1$/),
  artifact('org/slf4j', 'slf4j-api', /^2\.0\.\d+$/),
]
const run = spawnSync(java, ['-cp', cp.join(delimiter), join(root, 'scripts/academy/KafkaLab.java')], {
  stdio: 'inherit', windowsHide: true, timeout: 30000
})
if (run.error) throw run.error
process.exitCode = run.status ?? 1
