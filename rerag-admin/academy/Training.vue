<script setup lang="ts">
import { computed, ref } from 'vue'
import { RefreshCw, Check, Copy, ArrowRight } from '@lucide/vue'
import { library, param, status, passed, refresh } from './model'
import { plain } from './reader'
const x = computed(
  () => library.value!.exercises.find((e) => e.id === param.value) || library.value!.exercises[0],
)
const book = computed(() => library.value!.books.find((b) => b.id === (x.value.task ? 'stack' + String(Number(x.value.id)-20).padStart(2,'0') : 'source' + x.value.id)))
const task = computed(() =>
  x.value.task ? x.value.task : x.value.id==="20" ? "先过滤越权、旧版、空白资料，再检查每个问题是否有唯一且直接的依据。尝试加入自己的反例。" : plain(
    book.value?.body.split('## 自己写一遍')[1]?.split('## ')[0]?.trim().split('完成后')[0] ||
      '从五个空函数开始，写出能按渠道和日期过滤、按标题查找、生成和核验引用的最小问答。先让切换日通过，再分别处理歧义、错单位和无权限。',
  ),
)
const copied = ref('')
async function copy(cmd: string) {
  try {
    await navigator.clipboard.writeText(cmd)
    copied.value = cmd
    setTimeout(() => (copied.value = ''), 1800)
  } catch {
    copied.value = 'fail'
  }
}
</script>
<template>
  <div class="row">
    <h1>编码训练营</h1>
    <button class="text" @click="refresh"><RefreshCw />刷新进度</button>
  </div>
  <p>
    18 个核心方法、2 个综合练习与 18 个后端练习 · 本机通过 {{ passed }} / {{ library!.exercises.length }} 题 ·
    {{ status?.java ? 'JDK 21 已就绪' : '请先配置 JDK 21' }}
  </p>
  <div class="actions filters">
    <a v-for="e in library!.exercises" :class="{ active: x.id === e.id }" :href="'#code/' + e.id"
      ><Check v-if="status?.practice[e.id] === '已通过'" />{{ e.id }}</a
    >
  </div>
  <section :key="x.id">
    <div class="row">
      <b class="tag">JAVA　/　{{ x.id }}</b
      ><span>{{ status?.practice[x.id] }}</span>
    </div>
    <h2>{{ book?.title || (x.id==='20'?'专线审核策略':'从零组装一个最小 RAG') }}</h2>
    <p class="wrap">{{ task }}</p>
    <a class="text" v-if="book" :href="'#books/' + book.id">查看项目断点<ArrowRight /></a>
    <h3>01　创建作业，再运行一次测试</h3>
    <p>
      在仓库根目录打开 PowerShell，依次执行下面的命令。创建不会覆盖已有作业。首次测试应看到 TODO，再用 IDEA
      修改 <code>.m2/academy/{{ x.name }}</code> 并重跑第二条。
    </p>
    <div
      class="command"
      v-for="cmd in ['init', 'test'].map((op) => 'node scripts/academy/practice.mjs ' + op + ' ' + x.id)"
    >
      <code>{{ cmd }}</code
      ><button class="icon" title="复制命令" @click="copy(cmd)">
        <Check v-if="copied === cmd" /><Copy v-else />
      </button>
    </div>
    <p v-if="copied === 'fail'">当前浏览器未授权剪贴板，请选中上面的命令复制。</p>
    <h3>02　保留断言，自己补全函数</h3>
    <details open>
      <summary>作业骨架与测试</summary>
      <pre>{{ x.starter }}</pre>
    </details>
    <h3>03　核对边界</h3>
    <p>
      看到 PASS
      后再造一条失败用例，解释为什么会错。刷新进度只核对本地通过记录与文件版本，修改后需重测。作业放在忽略目录，清理前请备份。
    </p>
    <details>
      <summary>查看参考实现 · 不计入进度</summary>
      <pre>{{ x.solution }}</pre>
    </details>
    <a class="text" v-if="Number(x.id) < library!.exercises.length" :href="'#code/' + library!.exercises[Number(x.id)].id"
      >下一题<ArrowRight
    /></a>
  </section>
</template>
