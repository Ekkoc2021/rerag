<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { user, useTask } from '../api'
import { time } from '../domain'

interface Asset {
  code: string
  version: number
  site: string
  room: string
  model: string
  team: string
  expected: string
  until: string
}
interface Item {
  asset: Asset
  state: string
  reviewer?: string
  scan?: string
  anchor?: string
}
const access = user.value!.access
const writable =
  access.permissions.includes('OPERATE') &&
  access.permissions.includes('PUBLISH') &&
  access.publicationSpaces.includes('staff')
const states: Record<string, string> = {
  PENDING: '待核对',
  READY: '核对通过',
  HOLD: '暂停交接',
  RETIRED: '已换版',
  EXPIRED: '已到期',
}
const { run, busy, error, request } = useTask()
const items = ref<Item[]>([])
const editing = ref<Asset>()
const info = ref('')
const history = ref(false)
const visible = computed(() => items.value.filter((i) => history.value || i.state !== 'RETIRED'))
async function refresh() {
  items.value = await request('meeting/assets?history=true')
}
onMounted(() => run(refresh))
function begin(asset?: Asset) {
  editing.value = asset
    ? { ...asset, version: asset.version + 1 }
    : {
        code: '',
        site: '',
        room: '',
        team: '',
        model: '',
        expected: '',
        version: 1,
        until: '2033-07-01T00:00:00Z',
      }
  info.value = ''
}
function publish() {
  run(async () => {
    await request('meeting/assets', { body: editing.value })
    editing.value = undefined
    info.value = '新版本已登记。请上传扫描单核对后再交接。'
    await refresh()
  })
}
function verify(asset: Asset, event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  run(async () => {
    info.value = ''
    if (file.size > 2097152) throw new Error('单页文件过大')
    const contentBase64 = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result).split(',')[1])
      reader.onerror = () => reject(new Error('读取失败'))
      reader.readAsDataURL(file)
    })
    const check = await request<{ status: string; issue: string }>('meeting/assets/check', {
      body: { code: asset.code, version: asset.version, image: { filename: file.name, contentBase64 } },
    })
    info.value = states[check.status] + (check.issue ? ' · ' + check.issue : '')
    await refresh()
  })
}
</script>
<template>
  <details class="panel assets">
    <summary>设备台账与扫描单核对</summary>
    <p class="hint">
      台账由运维人员维护。新版本先暂停交接，单页 OCR 与已核实的标准字段一致才放行。仅处理授权的内部巡检单。
    </p>
    <div class="spread">
      <label><input type="checkbox" v-model="history" /> 查看历史版本</label>
      <button :disabled="busy" @click="run(refresh)">刷新台账</button>
      <button v-if="writable" :disabled="busy" @click="begin()">登记设备</button>
    </div>
    <p v-if="info" role="status">{{ info }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <form v-if="editing" @submit.prevent="publish">
      <fieldset :disabled="busy">
        <label
          >资产编号<input
            required
            pattern="[A-Z0-9\-]{3,32}"
            :disabled="editing.version > 1"
            v-model="editing.code"
        /></label>
        <label>园区<input required v-model="editing.site" /></label>
        <label>场地<input required v-model="editing.room" /></label>
        <label>型号原文<input required v-model="editing.model" /></label>
        <label>维护团队<input required v-model="editing.team" /></label>
        <label>失效时间（ISO 8601）<input required v-model="editing.until" /></label>
        <label>已核实的标准单据全文<textarea required rows="5" v-model="editing.expected" /></label>
        <button class="primary">登记 v{{ editing.version }}</button>
        <button type="button" @click="editing = undefined">取消</button>
      </fieldset>
    </form>
    <article
      class="record"
      v-for="{ asset: a, state, scan, anchor, reviewer } in visible"
      :key="a.code + a.version"
    >
      <div class="spread">
        <b>{{ a.site }} · {{ a.room }} / {{ a.code }} · v{{ a.version }}</b
        ><span class="chip">{{ states[state] }}</span>
      </div>
      <p>{{ a.model }} · {{ a.team }} · {{ time(a.until) }} 到期</p>
      <div class="pair">
        <p>标准记录<br />{{ a.expected }}</p>
        <p>识别结果 · {{ anchor || '待上传' }} {{ reviewer }}<br />{{ scan }}</p>
      </div>
      <div class="spread" v-if="writable && state !== 'RETIRED'">
        <label
          >核对扫描单<input
            type="file"
            :disabled="busy"
            accept=".png,.jpg,.jpeg,.pdf"
            @change="verify(a, $event)"
        /></label>
        <button :disabled="busy" @click="begin(a)">修订台账</button>
      </div>
    </article>
  </details>
</template>
<style scoped>
.assets {
  padding: 18px;
  overflow-wrap: anywhere;
  min-width: 0;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
.pair,
fieldset {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(220px, 100%), 1fr));
  gap: 12px;
  min-width: 0;
  align-items: start;
}
.pair p {
  white-space: pre-wrap;
  padding: 10px;
  background: #f3f8f9;
  border-radius: 10px;
}
fieldset {
  margin-top: 12px;
  border: 0;
}
fieldset label {
  display: grid;
  gap: 4px;
  min-width: 0;
}
input,
textarea {
  max-width: 100%;
  min-width: 0;
}
.spread {
  flex-wrap: wrap;
}
</style>
