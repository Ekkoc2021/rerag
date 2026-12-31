<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { Database, RefreshCw, CircleCheck, TriangleAlert } from '@lucide/vue'
import { modes } from '../../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import UsageLedger from '../components/UsageLedger.vue'
import CapacityPanel from '../components/CapacityPanel.vue'
import { notify, useTask, liveEnabled, receiptsEnabled, reconciliationEnabled } from '../api'
import { number, time } from '../domain'
import type { Platform } from '../model'
import Progress from '../components/Progress.vue'
import Status from '../components/Status.vue'
const { busy, error, request, run } = useTask()
interface ModeUsage {
  mode: string
  total: number
  answered: number
  thinking: number
  input: number
  output: number
  reasoning: number
  first_ms: number | null
  elapsed_ms: number
  speed: number | null
  queue_ms?: number | null
  reductions?: number
  cancelled: number
  uncertain: number
  errors: number
  fallback: number
}
interface GenerationMetrics {
  node: string
  mode: keyof typeof modes
  attempts: number
  complete: number
  missing: number
  pending: number
  orphan: number
  capped: number
  timed_out: number
  backups: number
  p95: number | null
}
const receipts = ref<GenerationMetrics[]>([])
const usage = ref<ModeUsage[]>([])
const data = ref<Platform>()
const vector = computed(() => data.value?.vectors[0])
async function load() {
  data.value = await request<Platform>('platform/status')
  if (receiptsEnabled.value) receipts.value = await request<GenerationMetrics[]>('answers/receipts')
  if (liveEnabled.value) usage.value = await request<ModeUsage[]>('answers/metrics')
}
const refresh = () => run(load)
onMounted(refresh)
function synchronize() {
  if (!confirm('将按当前租户的知识版本重建 Milvus 向量集合。可能需要几分钟，确认开始？')) return
  run(async () => {
    const result = await request<{ count: number; epoch: number }>('platform/vectors', { body: {} })
    notify('已同步 ' + result.count + ' 条向量 · 知识版本 ' + result.epoch)
    await load()
  })
}
</script>
<template>
  <Progress v-bind="{ busy, error }" @retry="refresh" />
  <CapacityPanel v-if="data?.capacity" :sample="data.capacity" :busy="busy" @refresh="refresh" />
  <section v-if="liveEnabled" class="panel">
    <div class="panel-title">
      <h2>流式问答 · 近 24 小时</h2>
      <button v-if="!data?.capacity" :disabled="busy" @click="refresh"><RefreshCw />刷新统计</button>
    </div>
    <div class="stream-usage" v-if="usage.length">
      <article v-for="row in usage" :key="row.mode">
        <strong>{{ modes[row.mode as keyof typeof modes] }}</strong>
        <span>{{ row.answered }} / {{ row.total }} 次应答</span>
        <b>{{ row.first_ms === null ? '—' : (row.first_ms / 1000).toFixed(2) + ' s' }}</b>
        <small>首字 P95 · 总耗时 P95 {{ (row.elapsed_ms / 1000).toFixed(2) }} s</small>
        <small>{{ row.speed ?? '—' }} token/s · 实际思考 {{ row.thinking }} 次</small>
        <small>输入 {{ number(row.input) }} · 输出 {{ number(row.output) }}</small>
        <small>其中推理 {{ number(row.reasoning) }} token</small>
        <small v-if="row.queue_ms != null"
          >等待 P95 {{ row.queue_ms }} ms · 预算收尾 {{ row.reductions }} 次</small
        >
        <small>取消 {{ row.cancelled }} · 异常 {{ row.errors }} · 备用 {{ row.fallback }}</small>
        <small v-if="row.uncertain">用量回执缺失或早期未标记 {{ row.uncertain }} 次</small>
      </article>
    </div>
    <p v-else class="hint">暂无记录。在问答工作台提问后刷新即可查看。</p>
    <p class="hint">
      仅统计本租户。首字指首段已核验正文。用量来自本次检索决策与生成回执，推理已包含在输出中，未折算费用。
    </p>
  </section>
  <UsageLedger v-if="reconciliationEnabled" />
  <section class="panel" v-if="receiptsEnabled">
    <div class="panel-title">
      <h2>生成回执 · 近 24 小时</h2>
      <span class="hint">按实例与请求模式</span>
    </div>
    <div class="ledger" v-if="receipts.length">
      <article v-for="r in receipts" :key="r.node + r.mode">
        <div class="ledger-title">
          <strong>{{ modes[r.mode] }}</strong>
          <span>实例 {{ r.node.toUpperCase() }}</span>
        </div>
        <div class="ledger-rate">
          <b>{{ ((100 * r.complete) / r.attempts).toFixed(1) }}%</b>
          <small>{{ number(r.complete) }} / {{ number(r.attempts) }} 次完整</small>
        </div>
        <meter
          :value="r.complete"
          :max="r.attempts"
          :aria-label="r.node + ' ' + modes[r.mode] + ' 回执完整率'"
        />
        <p>
          生成 P95 {{ r.p95 == null ? '—' : (r.p95 / 1000).toFixed(2) + ' s' }} · 长度触顶 {{ r.capped }}
        </p>
        <p>超时 {{ r.timed_out }} · 备用 {{ r.backups }} · 等待回执 {{ r.pending }}</p>
        <p :class="{ 'needs-review': r.orphan || r.missing }">
          回执不全 {{ r.missing }} · 超过一分钟未结 {{ r.orphan }}
        </p>
      </article>
    </div>
    <p v-else class="hint">暂无生成调用。命中缓存和直接拒答不会增加调用次数。</p>
    <p class="hint">
      一次提问可能重试或切换模型。这里按生成调用计数，包含修正和备用，不含规划、评估。未结和缺失用量请对照供应商账单核查。
    </p>
  </section>
  <template v-if="data">
    <section class="panel">
      <div class="panel-title">
        <h2><Database />知识版本 {{ data.epoch }}</h2>
        <button :disabled="busy" class="primary" @click="synchronize"><RefreshCw />同步向量</button>
      </div>
      <div v-if="vector?.epoch === data.epoch" class="ok">
        <CircleCheck />Milvus 已与当前版本同步 · {{ number(vector.total) }} 条向量 ·
        {{ time(vector.created) }}
      </div>
      <div v-else class="warning">
        <TriangleAlert />{{
          vector ? '向量版本 ' + vector.epoch + ' 落后于当前知识版本' : '尚无已发布的向量版本'
        }}
      </div>
      <div class="stats-line">
        <span
          >缓存条目 <b>{{ number(data.cache.live) }}</b></span
        ><span
          >缓存命中 <b>{{ number(data.cache.hits) }}</b></span
        >
        <span
          >缓存异常 <b>{{ number(data.cache.errors) }}</b></span
        >
      </div>
      <h3>当前告警 · {{ data.alerts.length }}</h3>
      <div v-if="!data.alerts.length" class="ok"><CircleCheck />未发现活动告警</div>
      <div v-for="row in data.alerts" :key="row.category" class="warning">
        {{ row.category }} · 首次出现 {{ time(row.opened) }} · 最近出现 {{ time(row.last_seen) }}
      </div>
    </section>
    <section class="panel">
      <h2>在线质量 · 近 12 个窗口</h2>
      <small
        >每分钟记录前五分钟，窗口有重叠。新计算耗时不含缓存和 HTTP 错误。拒答包含正确的权限拒答。</small
      >
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>窗口截止</th>
              <th>新计算 / 缓存</th>
              <th>拒答</th>
              <th>校验失败</th>
              <th>降级</th>
              <th>无引用回答</th>
              <th>新计算 P95</th>
              <th>差评 / 反馈</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="w in data.quality" :key="w.end">
              <td>{{ time(w.end) }}</td>
              <td>{{ w.fresh }} / {{ w.cached }}</td>
              <td>{{ w.refused }}</td>
              <td>{{ w.verificationFailures }}</td>
              <td>{{ w.degraded }}</td>
              <td>{{ w.uncited }}</td>
              <td>{{ w.fresh ? w.p95 + ' ms' : '—' }}</td>
              <td>{{ w.negative }} / {{ w.feedback }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <small v-if="!data.quality?.length">等待首次采样</small>
    </section>
    <section class="panel">
      <h2>模型用量 · 近 24 小时</h2>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>模型</th>
              <th>调用</th>
              <th>输入 Token</th>
              <th>输出 Token</th>
              <th>用量缺失</th>
              <th>失败</th>
              <th>降级</th>
              <th>估算费用</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="u in data.usage" :key="u.model">
              <td>{{ u.model }}</td>
              <td>{{ number(u.calls) }}</td>
              <td>{{ number(u.input) }}</td>
              <td>{{ number(u.output) }}</td>
              <td>{{ u.unknown }}</td>
              <td>{{ u.errors }}</td>
              <td>{{ u.fallbacks }}</td>
              <td>{{ u.estimatedCost ?? '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="hint">费用按服务端配置的模型单价估算。缺少单价或用量时显示 —。</p>
    </section>
    <div class="split">
      <section class="panel">
        <h2>策略实验 · 近 24 小时</h2>
        <p v-if="!data.policies.length" class="hint">暂无实验记录</p>
        <div v-for="r in data.policies" :key="r.mode" class="list-line">
          <strong>{{ r.mode }}</strong
          ><span>{{ r.runs }} 次 · 平均 {{ r.ms }} ms</span>
        </div>
      </section>
      <section class="panel">
        <h2>租户任务分布</h2>
        <p v-if="!data.jobs.length" class="hint">暂无入库任务</p>
        <div v-for="r in data.jobs" :key="r.state" class="list-line">
          <Status :value="r.state" /><strong>{{ r.total }}</strong>
        </div>
      </section>
    </div>
  </template>
</template>

<style scoped>
.stream-usage {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(225px, 100%), 1fr));
  gap: 12px;
  margin: 14px 0;
}
.stream-usage article {
  border: 1px solid #dfe6ff;
  border-radius: 15px;
  padding: 16px 18px;
  color: #293c73;
  background: linear-gradient(125deg, #f5f8ff, #f8f6ff);
  font-variant-numeric: tabular-nums;
}
.stream-usage span {
  float: right;
  color: #546ab9;
  font-size: 12px;
}
.stream-usage b {
  display: block;
  font-size: 26px;
  margin-top: 7px;
  letter-spacing: -0.6px;
}
.stream-usage small {
  display: block;
  margin: 3px 0;
  color: #58658a;
}
.ledger {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, max(244px, 29%)), 1fr));
  gap: 12px;
}
.ledger article {
  min-width: 0;
  padding: 16px;
  border-radius: 14px;
  border: 1px solid #e1e8f5;
  background: linear-gradient(145deg, #f6f9ff, #fff 70%);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.ledger-title,
.ledger-rate {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}
.ledger-title {
  justify-content: space-between;
}
.ledger-title span {
  padding: 3px 8px;
  border-radius: 7px;
  background: #e9efff;
  color: #3755b0;
  font-size: 11px;
  overflow-wrap: anywhere;
}
.ledger-rate b {
  font-size: 25px;
  letter-spacing: -0.8px;
}
.ledger-rate {
  margin-top: 12px;
}
.ledger meter {
  width: 100%;
  height: 10px;
  margin: 5px 0 10px;
}
.ledger meter::-webkit-meter-bar {
  border: 0;
  background: #e7edf6;
}
.ledger meter::-webkit-meter-optimum-value {
  background: #5376ed;
}
.ledger small,
.ledger p {
  color: #56698b;
  margin: 5px 0;
  font-size: 12px;
}
.ledger .needs-review {
  color: #9b480e;
  font-weight: 600;
}
</style>
