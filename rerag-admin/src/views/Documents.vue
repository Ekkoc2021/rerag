<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { UploadCloud, FileText, History, Layers, Trash2 } from '@lucide/vue'
import Grid from '../components/Grid.vue'
import Modal from '../components/Modal.vue'
import Upload from '../components/Upload.vue'
import Progress from '../components/Progress.vue'
import { user, useTask, notify } from '../api'
import { canWithdraw, spaceName, time, number } from '../domain'
import type { Doc, Version } from '../model'
const session = user.value!
const { spaces, publicationSpaces } = session.access
const requestedSpace = new URLSearchParams(location.hash.split('?')[1]).get('space')
const space = ref(
  requestedSpace && spaces.includes(requestedSpace) ? requestedSpace : [...spaces].sort()[0],
)
const { busy, run, request, error } = useTask()
const rows = ref<Doc[]>([])
const versions = ref<Version[]>([])
const previous = ref<Doc>()
const upload = ref(false)
const removing = ref<Version>()
const typed = ref('')
const chunks = computed(() => rows.value.reduce((sum, row) => sum + row.chunkCount, 0))
async function load() {
  rows.value = []
  const result = await request<{ documents: Doc[] }>('knowledge-bases/' + space.value + '/documents')
  rows.value = result.documents.sort((a, b) => Date.parse(b.updatedAt) - Date.parse(a.updatedAt))
}
const refresh = () => run(load)
onMounted(refresh)
function openUpload(row?: Doc) {
  previous.value = row
  upload.value = true
}
function show(row: Doc) {
  run(async () => {
    versions.value = await request<Version[]>(
      'admin/documents/' + encodeURIComponent(row.documentId) + '/versions',
    )
  })
}
function withdraw() {
  const item = removing.value
  if (!item || typed.value !== item.documentId) return
  run(async () => {
    await request('documents/' + encodeURIComponent(item.documentId) + '?version=' + item.version, {
      method: 'DELETE',
    })
    removing.value = undefined
    versions.value = []
    notify('已撤回 ' + item.documentId + ' · v' + item.version)
    await load()
  })
}
</script>
<template>
  <section class="panel">
    <div class="panel-title">
      <div>
        <h2>文档目录</h2>
        <small>当前空间共 {{ number(rows.length) }} 篇文档，{{ number(chunks) }} 个最新版本片段</small>
      </div>
      <button
        v-if="publicationSpaces.includes(space)"
        class="primary"
        :disabled="busy"
        @click="openUpload()"
      >
        <UploadCloud />发布文档
      </button>
    </div>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      :key="space"
      :rows="rows"
      :busy="busy"
      :columns="['文档编号', '最新版本', '片段数', '更新时间', '操作']"
      :row-id="(r) => r.documentId"
      :search="(r) => r.documentId"
      hint="搜索文档编号"
    >
      <template #tools
        ><select v-model="space" aria-label="知识空间" :disabled="busy" @change="refresh">
          <option v-for="s in spaces" :key="s" :value="s">{{ spaceName(s) }} · {{ s }}</option>
        </select></template
      >
      <template #default="{ row }"
        ><td>
          <button class="link file" :disabled="busy" @click="show(row)">
            <FileText />{{ row.documentId }}
          </button>
        </td>
        <td>
          <span class="chip">v{{ row.version }}</span>
        </td>
        <td>{{ row.chunkCount }}</td>
        <td>{{ time(row.updatedAt) }}</td>
        <td>
          <button class="link" :disabled="busy" @click="show(row)">版本详情</button
          ><button
            v-if="publicationSpaces.includes(space)"
            class="link"
            :disabled="busy"
            @click="openUpload(row)"
          >
            新版本
          </button>
        </td></template
      >
    </Grid>
  </section>
  <Upload
    v-if="upload"
    mode="direct"
    :space="space"
    :previous="previous"
    @close="upload = false"
    @saved="
      () => {
        upload = false
        refresh()
      }
    "
  />
  <Modal v-if="versions.length" title="文档版本" :busy="busy" @close="versions = []">
    <h3><History />{{ versions[0].documentId }}</h3>
    <article v-for="v in versions" :key="v.version" class="record">
      <div class="spread">
        <strong>v{{ v.version }} · {{ spaceName(v.knowledgeSpace) }}</strong>
        <button
          v-if="canWithdraw(session, v.documentId, v.knowledgeSpace)"
          class="danger"
          @click="
            () => {
              removing = v
              typed = ''
            }
          "
        >
          <Trash2 />撤回此版本
        </button>
      </div>
      <p>
        <Layers />{{ v.chunkCount }} 个片段 · {{ v.trustLevel === 'OFFICIAL' ? '官方资料' : '经验资料' }}
      </p>
      <dl>
        <dt>更新时间</dt>
        <dd>{{ time(v.updatedAt) }}</dd>
        <dt>有效期</dt>
        <dd>
          {{ v.validFrom ? time(v.validFrom) : '不限' }} 至 {{ v.validUntil ? time(v.validUntil) : '不限' }}
        </dd>
        <dt>业务维度</dt>
        <dd>
          {{
            Object.entries(v.dimensions)
              .map(([k, val]) => k + ' = ' + val)
              .join(' · ') || '不限'
          }}
        </dd>
      </dl>
    </article>
  </Modal>
  <Modal v-if="removing" title="撤回确认" :busy="busy" @close="removing = undefined">
    <form @submit.prevent="withdraw">
      <p>
        将撤回 {{ spaceName(removing.knowledgeSpace) }} 中的 {{ removing.documentId }} · v{{
          removing.version
        }}。撤回会使该版本退出检索。存在旧版本时须先处理旧版本。
      </p>
      <label>输入完整文档编号确认<input v-model="typed" required autocomplete="off" /></label>
      <p v-if="error" class="danger">{{ error }}</p>
      <footer>
        <button type="button" @click="removing = undefined">取消</button
        ><button class="destructive" :disabled="typed !== removing.documentId || busy">确认撤回</button>
      </footer>
    </form>
  </Modal>
</template>
