<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { bank, defenses, draw, timeLeft, type Round } from './defense'
import { library, oralScores, download } from './model'
import { assess } from './quiz'

const pool = bank(library.value!.questions)
const all = pool.concat(defenses)
const wrong = computed(() => all.filter((r) => oralScores.value[r.id] < 2))
const mode = ref('defense')
const size = ref(5)
const duration = ref(180)
const source = computed(() =>
  mode.value === 'defense' ? defenses : mode.value === 'weak' ? wrong.value : pool,
)
const plan = ref<Round[]>([])
const current = ref(0)
const item = computed(() => plan.value[current.value])
const phase = ref<'setup' | 'main' | 'follow' | 'probe' | 'review' | 'end'>('setup')
const first = ref('')
const second = ref('')
const timedOut = ref(false)
const choice = ref('')
const marks = ref<boolean[]>([])
const seconds = ref(0)
let deadline = 0
let timer: ReturnType<typeof setInterval> | undefined
const transcript = ref<
  { id: string; main: string; follow: string; test: string; ok: boolean; grade: number; timeout: boolean }[]
>([])
const criteria = [
  '用自己的话说清需求、方案和取舍',
  '说出一条可定位的源码或实验依据',
  '追问中说明失败条件和补救办法',
]
const passed = computed(() => transcript.value.filter((t) => t.grade >= 2).length)
function stop() {
  clearInterval(timer)
}
onUnmounted(stop)
function expire() {
  seconds.value = timeLeft(deadline, Date.now())
  if (seconds.value === 0) {
    timedOut.value = true
    phase.value = 'probe'
    stop()
  }
}
function begin() {
  first.value = second.value = choice.value = ''
  marks.value = [false, false, false]
  timedOut.value = false
  phase.value = 'main'
  deadline = Date.now() + duration.value * 1000
  seconds.value = duration.value
  stop()
  timer = setInterval(expire, 250)
}
function start() {
  plan.value = draw(source.value, size.value)
  if (!plan.value.length) return
  current.value = 0
  transcript.value = []
  begin()
}
function submit() {
  expire()
  if (phase.value === 'main') phase.value = 'follow'
  else if (phase.value === 'follow') {
    stop()
    phase.value = 'probe'
  }
}
const correct = computed(() => choice.value === item.value?.exam.correct)
const grade = computed(() => (timedOut.value ? 0 : assess(marks.value, correct.value)))
function choose(answer: string) {
  choice.value = answer
  phase.value = 'review'
}
function record() {
  const id = item.value.id
  transcript.value.push({
    id,
    main: first.value,
    follow: second.value,
    test: choice.value,
    ok: correct.value,
    grade: grade.value,
    timeout: timedOut.value,
  })
  oralScores.value = { ...oralScores.value, [id]: grade.value }
  if (current.value + 1 === plan.value.length) phase.value = 'end'
  else {
    current.value++
    begin()
  }
}
function reset() {
  stop()
  phase.value = 'setup'
  plan.value = []
  transcript.value = []
  first.value = second.value = choice.value = ''
}
</script>
<template>
  <section v-if="phase === 'setup'">
    <div class="kicker">主答 → 追问 → 判断 → 自评</div>
    <h2>先把答案说出来</h2>
    <div class="tabs">
      <button :aria-pressed="mode === 'defense'" @click="mode = 'defense'">项目答辩 · 6 题</button>
      <button :aria-pressed="mode === 'bank'" @click="mode = 'bank'">随机题库 · 150 题</button>
      <button :aria-pressed="mode === 'weak'" @click="mode = 'weak'">错题重练 · {{ wrong.length }}</button>
    </div>
    <div class="row actions">
      <label
        >本轮题量
        <select v-model="size" aria-label="本轮题量">
          <option v-for="n in [1, 3, 5, 10, 30, 150]" :key="n" :value="n">{{ n }}</option>
        </select></label
      >
      <label
        >每题主答与追问共用
        <select v-model="duration" aria-label="每题限时">
          <option v-for="s in [90, 180, 300, 600]" :key="s" :value="s">{{ s / 60 }} 分钟</option>
        </select></label
      >
    </div>
    <p>
      实际抽取
      {{
        Math.min(size, source.length)
      }}
      题，不重复。先口述，再输入要点。计时结束直接进入判断题，本题记为待重练。只保存各题最近一次分数，回答随页面关闭清除。
    </p>
    <button class="primary" :disabled="!source.length" @click="start">开始盲答</button>
  </section>
  <section v-else-if="phase === 'end'">
    <div class="figure">{{ passed }} / {{ plan.length }} 达标</div>
    <h2>本轮复盘</h2>
    <p>
      客观判断正确
      {{ transcript.filter((t) => t.ok).length }} 题。达标还需自评达到两分。分数供个人练习参考。
    </p>
    <div v-for="(t, i) in transcript" :key="t.id" class="hint" :class="{ caution: t.grade < 2 }">
      <b>{{ t.id }} · {{ t.grade }}/3 {{ t.timeout ? '超时' : '' }}</b
      >　{{ plan[i].title }}
      <details>
        <summary>回看作答</summary>
        <p>{{ t.main || '未完成' }}</p>
        <p>{{ t.follow || '未完成' }}</p>
        {{ plan[i].exam.reason }}
      </details>
    </div>
    <div class="row actions">
      <button
        class="primary"
        @click="download('oral-exam.json', { duration, transcript, questions: plan.map((p) => p.title) })"
      >
        下载本轮记录
      </button>
      <button class="outline" @click="reset">重新组卷</button>
    </div>
  </section>
  <section v-else>
    <div class="row actions">
      <span class="kicker">{{ current + 1 }} / {{ plan.length }}　{{ item.id }}</span>
      <span v-if="phase === 'main' || phase === 'follow'" class="figure">{{ seconds }} 秒</span>
      <button class="text" @click="reset">结束并清空本轮作答</button>
    </div>
    <h2>{{ item.title }}</h2>
    <p v-if="phase !== 'main'" class="hint">追问 · {{ item.follow }}</p>
    <template v-if="phase === 'main' || phase === 'follow'">
      <label v-if="phase === 'main'"
        >主答要点<textarea maxlength="3500" v-model="first" rows="5"></textarea>
      </label>
      <label v-else>追问要点<textarea maxlength="2000" v-model="second" rows="4"></textarea></label>
      <button class="primary" :disabled="!(phase === 'main' ? first : second).trim()" @click="submit">
        {{ phase === 'main' ? '提交主答，进入追问' : '提交追问，进入判断' }}
      </button>
    </template>
    <template v-if="phase === 'probe'">
      <p v-if="timedOut">本题超时，继续做判断题并复盘。</p>
      <h3>{{ item.exam.task }}</h3>
      <div class="tabs">
        <button
          v-for="v in item.exam.choices"
          :key="v"
          @click="choose(v)"
        >
          {{ v }}
        </button>
      </div>
    </template>
    <template v-if="phase === 'review'">
      <div class="hint" :class="{ caution: !correct }">
        {{ correct ? '判断正确' : '需要重练' }} · {{ item.exam.correct }}。{{ item.exam.reason }}
      </div>
      <h3>主答参考</h3>
      <p>{{ item.answer }}</p>
      <h3>追问参考</h3>
      <p>{{ item.reference }}</p>
      <details>
        <summary>对照我的回答</summary>
        <p>{{ first }}</p>
        <p>{{ second }}</p>
      </details>
      <label v-for="(text, i) in criteria" :key="text"
        ><input type="checkbox" v-model="marks[i]" />{{ text }}</label
      >
      <p>口述由自己评分，判断错最多 1 分，超时记 0 分。低于 2 分进入错题重练。</p>
      <button class="primary" @click="record">
        记录 {{ grade }} 分并{{ current + 1 === plan.length ? '结束' : '继续' }}
      </button>
    </template>
  </section>
</template>
<style scoped>
section {
  overflow-wrap: anywhere;
}
textarea {
  display: block;
  width: 100%;
  padding: 12px;
  resize: vertical;
  border-radius: 12px;
  border: 1px solid var(--line);
  margin-top: 10px;
}
button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
</style>
