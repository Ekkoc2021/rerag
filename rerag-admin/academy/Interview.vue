<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowRight, RotateCcw, BookOpen } from '@lucide/vue'
import { challenge, assess } from './quiz'
import { library, param, weak, scores } from './model'
const questions = library.value!.questions
const group = ref('')
const groups = [...new Set(questions.map((q) => q.group))]
const filtered = computed(() =>
  questions.filter(
    (q) => !group.value || q.group === group.value || (group.value === 'weak' && weak.value.includes(q.id)),
  ),
)
const q = computed(() => questions.find((x) => x.id === param.value) || questions[0])
const first = ref(''),
  second = ref(''),
  step = ref(1)
const choice = ref('')
const quiz = computed(() => challenge(q.value.group, q.value.id))
const correct = computed(() => choice.value === quiz.value.correct)
const grade = ref([false, false, false])
function reset() {
  choice.value = ''
  first.value = ''
  second.value = ''
  step.value = 1
  grade.value = [false, false, false]
}
watch(q, reset)
function choose(e: Event) {
  location.hash = 'interview/' + (e.target as HTMLSelectElement).value
}
function all() {
  group.value = ''
  change()
}
function change() {
  if (filtered.value.length) location.hash = 'interview/' + filtered.value[0].id
}
function save() {
  scores.value = { ...scores.value, [q.value.id]: assess(grade.value, correct.value) }
}
const following = computed(() => {
  const index = filtered.value.indexOf(q.value)
  return filtered.value[index + 1] || filtered.value[0]
})
</script>
<template>
  <h1>模拟面试</h1>
  <p>
    150 道主问题 · 30 组业务故障 · 先回答再看追问。仅保存自评与判断题的综合等级，离开页面会清除本次回答。
  </p>
  <div class="grid2">
    <select aria-label="面试专题" v-model="group" @change="change">
      <option value="">全部专题</option>
      <option value="weak">薄弱题 · {{ weak.length }}</option>
      <option v-for="g in groups">{{ g }}</option>
    </select>
    <select aria-label="选择题目" :value="q.id" @change="choose">
      <option v-for="item in filtered" :value="item.id">{{ item.id }}　{{ item.title }}</option>
    </select>
  </div>
  <section v-if="filtered.length && filtered.includes(q)" :key="q.id">
    <div class="row">
      <b class="tag">{{ q.id }}　/　{{ q.group }}</b
      ><button class="text" @click="reset"><RotateCcw />重答</button>
    </div>
    <h2>{{ q.title }}</h2>
    <textarea
      v-model.trim="first"
      rows="4"
      maxlength="2400"
      :readonly="step > 1"
      placeholder="先说业务约束，再解释你的设计和理由…"
    ></textarea>
    <button class="primary" v-if="step === 1" @click="step = 2" :disabled="!first">
      接受追问<ArrowRight />
    </button>
    <template v-if="step >= 2"
      ><h3>追问 · {{ q.follow }}</h3>
      <textarea
        rows="3"
        v-model.trim="second"
        :readonly="step > 2"
        maxlength="2400"
        placeholder="给出反例、证据或验证方法…"
      ></textarea>
      <div v-if="step >= 2" class="preview">
        <b>情景判断 · {{ quiz.task }}</b>
        <label class="check" v-for="option in quiz.choices"
          ><input type="radio" :disabled="step === 3" name="quiz" :value="option" v-model="choice" />{{
            option
          }}</label
        >
        <p v-if="step === 3">
          {{ correct ? '判断正确。' : '需复习，参考选择为「' + quiz.correct + '」。' }}{{ quiz.reason }}
        </p>
      </div>
      <button class="primary" v-if="step === 2" :disabled="!second || !choice" @click="step = 3">
        对照答案<ArrowRight /></button
    ></template>
    <template v-if="step === 3">
      <blockquote>主问题 · {{ q.answer }}<br /><br />追问 · {{ q.reference }}</blockquote>
      <details>
        <summary>再练一个故障场景 · {{ q.incident?.split('\n')[0] }}</summary>
        <p class="wrap">{{ q.incident?.split('\n').slice(1).join('\n').replaceAll('**', '') }}</p>
      </details>
      <h3>逐项自评</h3>
      <label
        class="check"
        v-for="(label, i) in [
          '主问题讲到了参考答案的关键机制',
          '追问有具体边界或反例',
          '能用项目源码、指标或测试证明',
        ]"
        ><input type="checkbox" v-model="grade[i]" />{{ label }}</label
      >
      <p>
        每项 1 分，情景判断答错时最高 1 分，低于 2 分加入薄弱题。建议对照
        <a class="text" :href="'#books/source' + q.source"><BookOpen />源码课 {{ q.source }}</a> 再练。
      </p>
      <div class="actions">
        <button class="primary" @click="save">记录自评 · {{ assess(grade, correct) }} / 3</button>
        <a v-if="following && following !== q" class="text" :href="'#interview/' + following.id"
          >下一题<ArrowRight
        /></a>
      </div>
      <p v-if="q.id in scores">
        已记录 {{ scores[q.id] }} 分 · {{ scores[q.id] < 2 ? '已加入薄弱题' : '可以尝试下一组' }}
      </p>
    </template>
  </section>
  <section v-else>
    <p>当前筛选没有待练题目。</p>
    <button class="primary" @click="all">返回全部</button>
  </section>
  <section>
    <h3>复习建议</h3>
    <p>
      已自评 {{ Object.keys(scores).length }} 题 · 待复习
      {{ weak.length }} 题。这里按练习结果推荐源码讲义，实际表达请找同伴交叉复核。
    </p>
    <div class="row item" v-for="item in questions.filter((item) => weak.includes(item.id))">
      <a :href="'#interview/' + item.id" @click="group = ''">{{ item.id }} {{ item.title }}</a
      ><a class="text" :href="'#books/source' + item.source">补课 {{ item.source }}</a>
    </div>
  </section>
</template>
