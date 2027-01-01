<script setup lang="ts">
import { reactive, computed } from 'vue'
import { capacity, type Assumptions } from '../sizing'
const input = reactive<Assumptions>({
  groups: 1,
  keys: 2,
  slots: 10,
  seconds: 2,
  rpm: 300,
  tpm: 300000,
  tokens: 1000,
  nodes: 2,
  local: 8,
  calls: 2,
  bypass: 20,
})
const fields: Record<keyof Assumptions, string> = {
  groups: '独立配额组',
  keys: '每组 Key 数',
  slots: '每组并发',
  seconds: '平均占用秒数',
  rpm: '每组 RPM',
  tpm: '每组 TPM',
  tokens: '每次 Token',
  nodes: 'Java 实例',
  local: '每实例并发',
  calls: '生成题平均外呼',
  bypass: '免调用占比 %',
}
const result = computed(() => capacity(input))
const presets = [
  { name: '客服与营业厅', calls: 1, bypass: 60, seconds: 1.5, tokens: 800 },
  { name: '宽带装维', calls: 2, bypass: 20, seconds: 2, tokens: 1000 },
  { name: '网络运维', calls: 3, bypass: 5, seconds: 6, tokens: 4000 },
]
function applyPreset({ calls, bypass, seconds, tokens }: (typeof presets)[number]) {
  Object.assign(input, { calls, bypass, seconds, tokens })
}
</script>
<template>
  <details class="sizing">
    <summary>容量推演 · 增加一把 Key 会更快吗？</summary>
    <p>修改假设即时比较。示例使用同规格的独立配额组，不读取真实凭证，不发起模型调用。</p>
    <div class="choices">
      <button v-for="p in presets" :key="p.name" type="button" @click="applyPreset(p)">{{ p.name }}</button>
    </div>
    <div class="controls">
      <label v-for="(label, key) in fields" :key="key"
        >{{ label }}<input v-model.number="input[key]" type="number" min="0" step="any"
      /></label>
    </div>
    <div v-if="result" class="forecast" aria-live="polite">
      <div class="numbers">
        <strong>{{ result.answers.toFixed(2) }} 题 / 秒</strong>
        <span>{{ input.groups * input.keys }} 把凭证 · {{ result.peak.toFixed(2) }} 次外呼 / 秒</span>
        <span>最先受限于 {{ result.bottleneck }}</span>
      </div>
      <div class="bars">
        <div v-for="i in result.caps" :key="i.label">
          <span>{{ i.label }}</span
          ><meter :value="i.value" min="0" :max="Math.max(...result.caps.map((i) => i.value), 1)" />{{
            i.value.toFixed(2)
          }}
        </div>
      </div>
    </div>
    <p v-else role="alert">
      请填写有效数值。实例和并发为正整数，耗时、Token 和外呼次数大于 0，免调用占比小于 100%。
    </p>
    <p>这是稳态模型侧上界。忽略检索、突发、重试、秒级配额和慢连接，无法直接承诺线上吞吐。</p>
  </details>
</template>
<style scoped>
.sizing {
  margin: 16px 0;
  border: 1px solid #829da442;
  border-radius: 14px;
  padding: 16px;
  text-align: left;
}
summary {
  cursor: pointer;
  font-weight: 650;
  font-size: 15px;
}
.controls {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(118px, 1fr));
  gap: 12px;
  margin: 17px 0;
}
.choices,
.forecast {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}
p,
label,
span,
.bars {
  font-size: 13px;
  line-height: 1.7;
}
label {
  display: grid;
  gap: 6px;
}
input {
  min-width: 0;
  width: 100%;
  padding: 8px;
  border: 1px solid #81949870;
  border-radius: 7px;
  background: transparent;
  color: inherit;
  box-sizing: border-box;
}
.forecast {
  padding: 18px;
  background: #0e4145;
  color: white;
  border-radius: 12px;
  align-items: center;
  gap: 18px;
}
.numbers,
.bars {
  display: grid;
  flex: 1 1 202px;
  gap: 6px;
  min-width: 0;
}
.numbers strong {
  font-size: 22px;
  color: white;
}
.forecast span {
  color: #d2edeb;
  overflow-wrap: anywhere;
}
.bars div {
  display: grid;
  grid-template-columns: 72px 1fr auto;
  align-items: center;
  gap: 6px;
}
meter {
  width: 100%;
  min-width: 0;
}
button {
  cursor: pointer;
  border-radius: 8px;
  padding: 7px 12px;
  background: #e3f2f2;
  color: #135652;
  border: 0;
}
</style>
