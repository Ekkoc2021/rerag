<script setup lang="ts">
import { computed, ref } from 'vue'
import Modal from '../components/Modal.vue'
import { versions, type Governance } from '../agents'
import { datasetName, type Overview, type Rate, type Run } from '../quality'
const props = defineProps<{
  data: Overview
  governance: Governance
  gateMode: boolean
  judgeReady: boolean
  seed?: Run
  initial?: string
  busy: boolean
  error: string
}>()
const emit = defineEmits<{ close: []; save: [body: object] }>()
const { catalog, allowedModels } = props.governance
const all = versions(catalog.agents)
const eligible = all.filter(
  (a) => catalog.checks[a.modelRef]?.ok && allowedModels.includes(catalog.models[a.modelRef].model),
)
const families = Array.from(new Set(all.map((a) => a.ref.split('@')[0])))
const family = ref(props.seed?.candidate.split('@')[0] || '')
const selectedGate = computed(() => props.data.gates.find((g) => g.agent === family.value))
const reason = ref('')
const candidate = ref(props.seed?.candidate || '')
const dataset = ref(props.seed?.dataset || props.initial || props.data.datasets[0]?.id || '')
const baseline = ref(props.seed?.baseline || '')
const semantic = ref(!!props.seed?.summary?.candidate.semantic)
const selected = computed(() => props.data.datasets.find((item) => item.id === dataset.value))
const rateModels = Array.from(
  new Set(
    Object.values(catalog.checks)
      .filter((c) => c.ok)
      .map((c) => c.reportedModel),
  ),
)
const rates = ref<Record<string, Partial<Rate>>>(Object.fromEntries(rateModels.map((model) => [model, {}])))
const localError = ref('')
let submission: { id: string; signature: string } | undefined
function usePolicy() {
  if (!props.gateMode) family.value = candidate.value.split('@')[0]
  const policy = selectedGate.value
  if (props.gateMode || policy?.dataset) {
    dataset.value = policy?.dataset || ''
    baseline.value = policy?.baseline || ''
    semantic.value = !!policy?.semantic
  }
  if (!props.gateMode && baseline.value === candidate.value) baseline.value = ''
}
function save() {
  localError.value = ''
  if (props.gateMode) {
    if (!dataset.value && !selectedGate.value?.dataset) {
      localError.value = '请先选择验收题集'
      return
    }
    if (
      !confirm(
        dataset.value
          ? '保存后，发布及回退都需要符合此策略的最近报告。确认保存？'
          : '确认停用此智能体的发布门禁？此操作会留下记录。',
      )
    )
      return
    emit('save', {
      agent: family.value,
      semantic: !!dataset.value && semantic.value,
      dataset: dataset.value || null,
      baseline: (dataset.value && baseline.value) || null,
      reason: reason.value,
      previous: selectedGate.value?.revision || 0,
    })
    return
  }
  const prices: Record<string, Rate> = {}
  for (const [model, r] of Object.entries(rates.value)) {
    const input = typeof r.input === 'number',
      output = typeof r.output === 'number'
    if (input !== output) {
      localError.value = '请为同一模型同时填写输入和输出单价'
      return
    }
    if (input && output) prices[model] = r as Rate
  }
  const signature = JSON.stringify([dataset.value, candidate.value, baseline.value, prices, semantic.value])
  if (submission?.signature !== signature) submission = { id: crypto.randomUUID(), signature }
  emit('save', {
    requestId: submission.id,
    semantic: semantic.value,
    dataset: dataset.value,
    candidate: candidate.value,
    baseline: baseline.value || null,
    rates: prices,
  })
}
</script>
<template>
  <Modal :title="gateMode ? '设置发布门禁' : '新建评测'" :busy="busy" @close="emit('close')">
    <form @submit.prevent="save">
      <fieldset :disabled="busy">
        <label v-if="gateMode"
          >受保护的智能体<select v-model="family" required @change="usePolicy">
            <option disabled value="">请选择智能体</option>
            <option v-for="id in families" :key="id">{{ id }}</option>
          </select></label
        >
        <label v-else
          >候选版本<select v-model="candidate" required @change="usePolicy">
            <option value="" disabled>选择要验证的版本</option>
            <option v-for="agent in eligible" :key="agent.ref" :value="agent.ref">
              {{ agent.name }} · {{ agent.ref }} · {{ agent.modelRef }}
            </option>
          </select></label
        >
        <small v-if="!eligible.length">请先创建智能体并验证模型连接，未发布的版本也可以评测。</small>
        <small v-if="!gateMode && selectedGate?.dataset"
          >此智能体已设置门禁，已带入指定题集和基线。改用其他条件的报告不能用于这项门禁。</small
        >
        <label
          >验收题集<select v-model="dataset" :required="!gateMode">
            <option value="">{{ gateMode ? '停用门禁' : '请选择题集' }}</option>
            <option v-for="d in data.datasets" :key="d.id" :value="d.id">
              {{ datasetName(d) }} · {{ d.size }} 题
            </option>
          </select></label
        >
        <label v-if="dataset"
          >对照版本<select v-model="baseline">
            <option value="">单版评测</option>
            <option
              v-for="a in eligible.filter((item) => item.ref !== candidate)"
              :key="a.ref"
              :value="a.ref"
            >
              {{ a.name }} · {{ a.ref }} · {{ a.modelRef }}
            </option>
          </select></label
        >
        <div v-if="selected" class="hint">
          通过率 ≥ {{ selected.rules.minPass }}% · 完整引用率 ≥ {{ selected.rules.minCitation }}% · P95 ≤
          {{ selected.rules.maxP95 }} ms · 最多退步 {{ selected.rules.maxRegressions }} 题 · 总量 ≤
          {{ selected.rules.maxTokens }} Token
        </div>
        <label v-if="dataset">
          <span
            ><input type="checkbox" v-model="semantic" :disabled="!judgeReady && !semantic" />
            {{ gateMode ? '门禁必须包含语义裁判' : '启用独立语义裁判' }}</span
          >
          <small>{{
            judgeReady
              ? '逐题向第二供应商发送问题、参考答案、回答和引文，另计用量。规则与语义须同时达到要求。'
              : '尚未配置裁判服务'
          }}</small>
        </label>
        <template v-if="gateMode">
          <label>变更原因<textarea v-model.trim="reason" required maxlength="250" rows="3" /></label>
          <small
            >每次发布都会检查候选版本对应的最新报告。基线必须完全匹配；若基线本身需要重新上线，请先调整门禁并重测。</small
          >
        </template>
        <template v-else>
          <details v-if="rateModels.length">
            <summary>成本估算 · 选填每百万 Token 的人民币单价</summary>
            <template v-for="model in rateModels" :key="model">
              <h3>{{ model }}</h3>
              <div class="fields">
                <label
                  >输入单价<input
                    type="number"
                    v-model.number="rates[model].input"
                    min="0"
                    max="9999999"
                    step="0.000001"
                /></label>
                <label
                  >输出单价<input
                    type="number"
                    v-model.number="rates[model].output"
                    min="0"
                    max="9999999"
                    step="0.000001"
                /></label>
              </div>
            </template>
            <small
              >使用模型回执名称匹配。未填或任一模型缺价时只展示
              Token。仅估算对话调用，不含向量化和重排。</small
            >
          </details>
          <small
            >将执行
            {{ (selected?.size || 0) * (baseline ? 2 : 1) }}
            次真实问答。每次可能包含多次模型调用并产生费用。任务在服务端执行，关闭页面后仍会继续。</small
          >
        </template>
        <p v-if="localError || error" class="warning" role="alert">{{ localError || error }}</p>
        <footer>
          <button type="button" @click="emit('close')">取消</button
          ><button class="primary">{{ gateMode ? '保存门禁' : '开始评测' }}</button>
        </footer>
      </fieldset>
    </form>
  </Modal>
</template>
