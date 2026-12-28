<script setup lang="ts">
import { computed, ref } from 'vue'
import { spaceName } from '../domain'
import { user } from '../api'
import {
  defaultRules,
  demoCases,
  parseCases,
  jsonLines,
  download,
  type Example,
  type Suite,
  type Rules,
} from '../quality'
import Modal from '../components/Modal.vue'
const props = defineProps<{ source?: Suite; derived?: boolean; busy: boolean; error: string }>()
const emit = defineEmits<{ close: []; save: [payload: object] }>()
const base = props.derived ? undefined : props.source?.dataset
const key = ref(base?.key || '')
const name = ref(base?.name || (props.derived ? '待改进题集' : ''))
const rules = ref({ ...(props.source?.dataset.rules || defaultRules) })
// A derived set must never edit the report's original annotations by reference.
const cases = ref<Example[]>(props.source ? parseCases(jsonLines(props.source.cases)) : [])
const localError = ref('')
const current = ref(-1)
const currentItem = computed(() => cases.value[current.value])
const advanced = ref('')
const labels: Record<keyof Rules, string> = {
  minPass: '最低通过率（%）',
  minCitation: '最低完整引用率（%）',
  maxP95: 'P95 上限（毫秒）',
  maxRegressions: '最多退步题数',
  maxTokens: '候选 Token 总上限',
}
function select(i: number) {
  current.value = i
  const item = cases.value[i]
  if (!item) return
  if (!item.refuse) item.refuse = undefined
  const { id, question, answer, refuse, note, ...options } = item
  advanced.value = JSON.stringify(options, null, 2)
}
function add() {
  cases.value.push({
    id: 'Q' + (cases.value.length + 1),
    question: '',
    grantedSpaces: [user.value!.access.spaces[0]],
    evidence: {},
  })
  select(cases.value.length - 1)
}
function remove() {
  cases.value.splice(current.value, 1)
  select(Math.min(current.value, cases.value.length - 1))
}
function applyOptions() {
  const item = currentItem.value
  if (!item) return
  const options = JSON.parse(advanced.value)
  if (!options || typeof options !== 'object' || Array.isArray(options))
    throw Error('标注字段需要 JSON 对象')
  const { id, question, answer, refuse, note } = item
  const merged = { ...options, id, question, answer, refuse: refuse || undefined, note }
  if (merged.refuse) {
    delete merged.answer
    delete merged.terms
    delete merged.versions
    delete merged.evidence
    delete merged.equivalents
  }
  cases.value[current.value] = merged
}
function addExample() {
  switchTo(current.value)
  if (!localError.value) add()
}
function switchTo(index: number) {
  try {
    applyOptions()
    select(index)
    localError.value = ''
  } catch {
    localError.value = '请先修正当前题目的 JSON 标注'
  }
}
function replace(items: Example[]) {
  if (cases.value.length && !confirm('替换本次编辑的所有题目？已保存的版本不会改变。')) return
  cases.value = items
  select(0)
  localError.value = ''
}
async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  try {
    if (file.size > 2000000) throw Error('请选择 2 MB 以内的文件')
    replace(parseCases(await file.text()))
  } catch (e) {
    localError.value = (e as Error).message
  }
  input.value = ''
}
function validate(save: boolean) {
  try {
    applyOptions()
    const valid = parseCases(jsonLines(cases.value))
    const denied = valid.find((c) => c.grantedSpaces?.some((s) => !user.value?.access.spaces.includes(s)))
    if (denied) throw Error(denied.id + ' 包含当前账号无权使用的知识空间')
    localError.value = ''
    if (save)
      emit('save', {
        key: key.value,
        name: name.value,
        previous: base?.version || 0,
        rules: rules.value,
        cases: valid,
      })
    else download((key.value || 'cases') + '.jsonl', jsonLines(valid))
  } catch (e) {
    localError.value = (e as Error).message
  }
}
select(cases.value.length ? 0 : -1)
</script>
<template>
  <Modal :title="base ? '新版本 · ' + base.key : '新建题集'" wide :busy="busy" @close="emit('close')">
    <form @submit.prevent="validate(true)">
      <fieldset :disabled="busy">
        <div class="fields">
          <label
            >题集标识<input
              v-model.trim="key"
              required
              :readonly="!!base"
              pattern="[a-z][a-z0-9_\-]{0,39}"
              title="小写字母开头，支持小写字母、数字、短横线和下划线"
              placeholder="如 retail-check"
          /></label>
          <label
            >题集名称<input v-model.trim="name" required maxlength="80" placeholder="如 营业厅报价验收"
          /></label>
        </div>
        <div class="actions">
          <button type="button" @click="replace(demoCases())">载入营业厅示例</button>
          <label class="link"
            >导入 JSONL 或 JSON<input type="file" accept=".jsonl,.json" @change="upload"
          /></label>
          <button type="button" :disabled="!cases.length" @click="validate(false)">导出题目</button>
        </div>
        <div class="actions">
          <select
            aria-label="切换题目"
            :value="current"
            @change="switchTo(Number(($event.target as HTMLSelectElement).value))"
          >
            <option v-if="!cases.length" :value="-1">还没有题目</option>
            <option v-for="(item, index) in cases" :key="index" :value="index">
              {{ index + 1 }} / {{ cases.length }} · {{ item.id }} · {{ item.question.slice(0, 26) }}
            </option>
          </select>
          <button type="button" @click="addExample" :disabled="cases.length >= 100">添加题目</button>
          <button type="button" v-if="currentItem" @click="remove">移除此题</button>
        </div>
        <template v-if="currentItem">
          <div class="fields">
            <label>题目编号<input v-model.trim="currentItem.id" required /></label>
            <label
              >预期行为<select v-model="currentItem.refuse">
                <option :value="undefined">回答并引用证据</option>
                <option value="NO_EVIDENCE">无证据，拒答</option>
                <option value="CONFLICT">证据冲突</option>
                <option value="OUT_OF_SCOPE">超出范围</option>
              </select></label
            >
          </div>
          <label>问题<input v-model.trim="currentItem.question" required maxlength="2000" /></label>
          <label v-if="!currentItem.refuse"
            >参考答案（供人工复核）<input v-model.trim="currentItem.answer" maxlength="2000"
          /></label>
          <label>检索范围与标注 JSON<textarea rows="7" v-model="advanced" spellcheck="false" /></label>
          <small
            >grantedSpaces 为授权空间数组，缺省为 course。可用空间为
            {{ user?.access.spaces.map((s) => spaceName(s) + ' (' + s + ')').join('、') }}。dimensions
            设置业务维度，asOf 设置带时区的生效时间。</small
          >
          <small v-if="!currentItem.refuse"
            >evidence 填文档编号和原文短句，versions 指定文档版本（默认 1），terms
            填答案必须包含的短语数组。equivalents
            可为同一文档版本登记等价原文数组。参考答案只用于判分和复核。</small
          >
          <small v-else>拒答题只核对拒答原因，保存时会清除该题的参考答案、证据与必含短语。</small>
          <label>备注<input v-model.trim="currentItem.note" maxlength="800" /></label>
        </template>
        <details>
          <summary>通过条件 · 通过率 ≥ {{ rules.minPass }}%，完整引用率 ≥ {{ rules.minCitation }}%</summary>
          <div class="fields">
            <label v-for="(label, field) in labels" :key="field"
              >{{ label
              }}<input
                type="number"
                v-model.number="rules[field]"
                :min="field === 'maxRegressions' || field === 'minCitation' ? 0 : 1"
                :max="field === 'maxTokens' ? 50000000 : field === 'maxP95' ? 600000 : 100"
                required
            /></label>
          </div>
          <small
            >拒答题须全部匹配。错误、降级、用量缺失、未解决的人工复核问题也会阻止放行。题集与条件一起保存为新版本。</small
          >
        </details>
        <div v-if="localError || error" role="alert" class="warning">{{ localError || error }}</div>
        <footer>
          <button type="button" @click="emit('close')">取消</button
          ><button class="primary" :disabled="!cases.length">保存题集版本</button>
        </footer>
      </fieldset>
    </form></Modal
  >
</template>
