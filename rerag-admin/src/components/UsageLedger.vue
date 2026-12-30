<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { FileCheck2, RefreshCw, Upload } from '@lucide/vue'
import { useTask, notify } from '../api'
import { number } from '../domain'

interface Entry {
  suffix: string
  reference: string | null
  route: string | null
  observed_in: number | null
  observed_out: number | null
  billed_in: number | null
  billed_out: number | null
  state: string
}
interface Report {
  internal: Record<'turns' | 'balanced' | 'pending' | 'incomplete' | 'mismatched' | 'unclosed', number>
  checks: { state: string; n: number }[]
  totals: {
    currency: string | null
    amount: string | null
    lines: number
    tokens_in: number
    tokens_out: number
  }[]
  exceptions: Entry[]
}
const labels: Record<string, string> = {
  MATCH: '用量一致',
  AWAITING: '待账单',
  DIFFERENCE: '用量或模型不同',
  INCOMPLETE: '缺用量',
  SUPPLEMENT: '账单补充',
  AMBIGUOUS: '重复编号',
  NO_ID: '缺供应商编号',
  BILL_ONLY: '只有账单',
  PENDING: '进行中',
}
const { request, run, busy, error } = useTask()
const ledger = ref<Report>()
const picker = ref<HTMLInputElement>()
const path = 'answers/reconciliation'
async function load() {
  ledger.value = await request<Report>(path)
}
const reload = () => run(load)
onMounted(reload)
async function select() {
  const file = picker.value?.files?.[0]
  if (!file || !picker.value) return
  picker.value.value = ''
  await run(async () => {
    if (file.size > 128 * 1024) throw Error('文件超过 128 KiB，请分批导入')
    const body = JSON.parse(await file.text())
    const n = body?.lines?.length
    if (!Array.isArray(body?.lines) || !n || n > 200 || typeof body.reference !== 'string')
      throw Error('请使用 JSON 格式的账单，每批 1 至 200 行')
    if (!confirm('请核实账单属于当前租户。确认导入 ' + n + ' 行？相同明细会跳过，冲突时整批撤回。')) return
    const result = await request<{ added: number; duplicates: number }>(path, { body })
    notify('新增 ' + result.added + ' 行 · 跳过重复 ' + result.duplicates + ' 行')
    await load()
  })
}
</script>

<template>
  <section class="panel reconciliation">
    <div class="panel-title">
      <h2><FileCheck2 />模型用量对账</h2>
      <div class="actions">
        <button :disabled="busy" @click="reload"><RefreshCw />复核</button>
        <button :disabled="busy" class="primary" @click="picker?.click()"><Upload />导入账单</button>
        <input ref="picker" type="file" accept=".json,application/json" hidden @change="select" />
      </div>
    </div>
    <p class="warning" v-if="error" role="alert">{{ error }}</p>
    <template v-if="ledger">
      <div class="balance">
        <div>
          <small>整轮用量相符</small
          ><b>{{ number(ledger.internal.balanced) }} / {{ number(ledger.internal.turns) }}</b>
        </div>
        <div>
          <small>内部差异</small><b>{{ ledger.internal.mismatched }}</b>
        </div>
        <div>
          <small>回执不全</small><b>{{ ledger.internal.incomplete }}</b>
        </div>
        <div>
          <small>未关闭 / 进行中</small
          ><b>{{ ledger.internal.unclosed }} / {{ ledger.internal.pending }}</b>
        </div>
      </div>
      <p class="hint">
        仅含当前租户启用对账以来的流式问答。内部核对包含规划、评估及生成。供应商账单按单次调用另计。
      </p>
      <div class="checks">
        <span v-for="item in ledger.checks" :key="item.state"
          >{{ labels[item.state] ?? item.state }} <strong>{{ number(item.n) }}</strong></span
        >
      </div>
      <p v-if="!ledger.totals.length" class="hint">尚未导入账单，实际收费待确认。</p>
      <p v-for="row in ledger.totals" :key="row.currency ?? 'none'" class="hint">
        {{ row.currency ?? '未标金额' }} {{ row.amount ?? '—' }} · {{ row.lines }} 行账单 · 输入
        {{ number(row.tokens_in) }} · 输出 {{ number(row.tokens_out) }} token
      </p>
      <details v-if="ledger.exceptions.length">
        <summary>查看最近 {{ ledger.exceptions.length }} 条待核实明细</summary>
        <article v-for="(row, index) in ledger.exceptions" :key="index">
          <strong>{{ labels[row.state] }}</strong>
          <span>{{ row.route ?? '外部' }} · …{{ row.suffix }} · {{ row.reference ?? '未匹配' }}</span>
          <span>实测 {{ row.observed_in ?? '—' }} / {{ row.observed_out ?? '—' }}</span>
          <span>账单 {{ row.billed_in ?? '—' }} / {{ row.billed_out ?? '—' }}</span>
        </article>
      </details>
      <details>
        <summary>账单格式及口径</summary>
        <p class="hint">
          导入已按租户核实的供应商明细 JSON，每批最多 200 行。id 为供应商请求编号，reasoning 包含在 output
          中，金额与三字母币种可成对省略。账单只追加，不修改原始回执。
        </p>
        <code
          >{"reference":"invoice-01","lines":[{"id":"provider-id","model":"model-name","input":101,"output":13,"reasoning":9,"currency":"CNY","amount":0.001}]}</code
        >
      </details>
    </template>
  </section>
</template>

<style scoped>
.reconciliation {
  font-variant-numeric: tabular-nums;
}
.actions,
.checks,
.panel-title {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.balance {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(145px, 100%), 1fr));
  gap: 12px;
  margin: 18px 0;
}
.balance div {
  background: #f3f7f8;
  border-radius: 13px;
  padding: 16px;
  color: #355665;
}
.balance b {
  display: block;
  font-size: 21px;
  color: #174b48;
  margin-top: 6px;
}
.checks {
  margin: 14px 0;
}
.checks span {
  color: #21564e;
  background: #e9f5ee;
  padding: 6px 11px;
  border-radius: 16px;
  font-size: 13px;
}
details {
  padding: 12px 0;
  border-top: 1px solid #dce7e5;
  overflow-wrap: anywhere;
}
summary {
  cursor: pointer;
  font-weight: 600;
  color: #245954;
  font-size: 14px;
}
article {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
  font-size: 13px;
}
article strong {
  color: #965225;
}
code {
  display: block;
  font-size: 13px;
}
</style>
