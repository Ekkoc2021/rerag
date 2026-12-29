<script setup lang="ts">
import { computed, ref } from 'vue'
import { FileUp } from '@lucide/vue'
import { user, useTask, notify } from '../api'
import { dimensions, spaceName } from '../domain'
import type { Doc } from '../model'
import Modal from './Modal.vue'

const props = defineProps<{ mode: 'direct' | 'job' | 'submit'; space?: string; previous?: Doc }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const { busy, error, request, run } = useTask()
const submit = props.mode === 'submit'
const queue = props.mode === 'job'
const action = submit ? '提交审批' : queue ? '加入队列' : '确认发布'
const spaces = user.value!.access.publicationSpaces
const target = ref(submit ? 'sandbox' : props.space || spaces[0])
const code = ref(props.previous?.documentId ?? (submit ? 'sandbox-' : ''))
const version = ref((props.previous?.version ?? 0) + 1)
const content = ref('')
const file = ref<File>()
const reading = ref(false)
const binary = computed(() => /\.(pdf|jpe?g|png)$/i.test(file.value?.name ?? ''))
const preview = ref<{ sourceAnchor: string; text: string }[]>([])
function inspect() {
  run(async () => {
    const selected = file.value
    if (!selected) return
    const chunks = await request<typeof preview.value>('graph/preview', {
      body: { filename: selected.name, contentBase64: await base64(selected) },
    })
    if (selected === file.value) preview.value = chunks
  })
}
const strategy = ref('STRUCTURED')
const trust = ref('OFFICIAL')
const dims = ref('')
const from = ref('')
const until = ref('')
const fileError = ref('')
async function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  const next = input.files?.[0]
  if (!next) return
  input.value = ''
  reading.value = true
  fileError.value = ''
  preview.value = []
  file.value = undefined
  content.value = ''
  try {
    const extension = next.name.split('.').pop()?.toLowerCase()
    if (
      !extension ||
      !(
        submit
          ? ['md']
          : queue
            ? ['txt', 'markdown', 'md']
            : ['txt', 'md', 'markdown', 'pdf', 'png', 'jpg', 'jpeg']
      ).includes(extension)
    )
      throw Error('不支持此文件格式')
    if (next.size > 2 * 1024 * 1024) throw Error('文件超过当前表单大小限制')
    if (!['pdf', 'png', 'jpg', 'jpeg'].includes(extension))
      content.value = new TextDecoder('utf-8', { fatal: true }).decode(await next.arrayBuffer())
    file.value = next
    if (!props.previous && !code.value.replace(/^sandbox-$/, '')) {
      const id = next.name.replace(/\.[^.]+$/, '')
      if (/^[a-zA-Z0-9_.-]+$/.test(id))
        code.value = submit && !id.startsWith('sandbox-') ? 'sandbox-' + id : id
    }
  } catch (e) {
    fileError.value = e instanceof Error ? e.message : '无法读取文件'
  } finally {
    reading.value = false
  }
}
function base64(data: File) {
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result).split(',')[1])
    reader.onerror = () => reject(Error('无法读取文件'))
    reader.readAsDataURL(data)
  })
}
const save = () =>
  run(async () => {
    const id = code.value.trim()
    if (id.includes('..') || !id || id === 'sandbox-' || id === '.') throw Error('请填写可用的文档编号')
    if (!binary.value && !content.value.trim()) throw Error('请填写正文或上传文件')
    if (from.value && until.value && from.value >= until.value) throw Error('失效时间需要晚于生效时间')
    const body = {
      documentId: id,
      version: version.value,
      knowledgeSpace: target.value,
      filename: file.value?.name || id + '.md',
      trustLevel: trust.value,
      dimensions: dimensions(dims.value),
      validFrom: from.value ? new Date(from.value).toISOString() : undefined,
      validUntil: until.value ? new Date(until.value).toISOString() : undefined,
      ...(binary.value ? { contentBase64: await base64(file.value!) } : { content: content.value }),
    }
    const url = submit
      ? 'lab/submissions'
      : queue
        ? 'platform/jobs?strategy=' + strategy.value
        : 'knowledge-bases/' + target.value + '/documents'
    const result = await request<{ id?: string; chunkCount?: number }>(url, { body })
    notify(
      submit
        ? '稿件已提交，等待审批'
        : queue
          ? '已加入任务队列'
          : '已发布 ' + id + '，共 ' + result.chunkCount + ' 个片段',
    )
    emit('saved')
  })
</script>
<template>
  <Modal
    :title="submit ? '提交沙箱稿件' : queue ? '新建入库任务' : previous ? '发布新版本' : '发布文档'"
    :busy="busy"
    @close="emit('close')"
  >
    <form @submit.prevent="save">
      <div class="fields">
        <label
          >文档编号<input
            v-model="code"
            required
            :readonly="!!previous"
            maxlength="128"
            :pattern="submit ? 'sandbox-[a-zA-Z0-9_.\\-]+' : '[a-zA-Z0-9_.\\-]+'"
            placeholder="例如 course-guide"
        /></label>
        <label
          >版本号<input
            v-model.number="version"
            required
            type="number"
            :min="(previous?.version || 0) + 1"
            max="9007199254740991"
        /></label>
        <label v-if="!submit"
          >知识空间<select v-model="target" required :disabled="!!previous">
            <option v-for="s in spaces" :value="s" :key="s">{{ spaceName(s) }}</option>
          </select></label
        >
        <label v-if="queue"
          >分块方式<select v-model="strategy">
            <option v-for="s in ['STRUCTURED', 'FIXED', 'RECURSIVE', 'PARENT', 'SEMANTIC']" :key="s">
              {{ s }}
            </option>
          </select></label
        >
        <label v-if="!submit"
          >可信级别<select v-model="trust">
            <option value="OFFICIAL">官方资料</option>
            <option value="EXPERIENCE">经验资料</option>
          </select></label
        >
      </div>
      <label class="drop"
        ><FileUp />{{
          file?.name ||
          (submit
            ? '选择 Markdown 文件'
            : queue
              ? '选择 Markdown / TXT 文件，最大 2 MB'
              : '选择 PDF / PNG / JPEG / Markdown / TXT 文件，最大 2 MB')
        }}
        <input
          class="sr"
          type="file"
          :disabled="reading"
          :accept="
            submit ? '.md' : queue ? '.txt,.md,.markdown' : '.txt,.md,.markdown,.pdf,.png,.jpg,.jpeg'
          "
          @change="selectFile"
      /></label>
      <small v-if="fileError" class="danger">{{ fileError }}</small>
      <section v-if="binary" class="record">
        <button type="button" :disabled="busy || reading" @click="inspect">预览解析与 OCR</button>
        <p class="hint">
          自动识别扫描页。@ocr 后的数字为页均置信度，发布前请核对原图中的编号、金额与单位。
        </p>
        <div v-if="preview.length" style="max-height: 260px; overflow: auto">
          <article v-for="(chunk, index) in preview" :key="index">
            <span class="chip">{{ chunk.sourceAnchor }}</span>
            <p style="white-space: pre-wrap; overflow-wrap: anywhere">{{ chunk.text }}</p>
          </article>
        </div>
      </section>
      <label v-if="!binary"
        >文档正文<textarea
          v-model="content"
          :maxlength="submit ? 200000 : 2097152"
          rows="7"
          required
          placeholder="可直接粘贴 Markdown 或纯文本，文件请使用 UTF-8 编码"
        ></textarea>
      </label>
      <details v-if="!submit">
        <summary>业务维度与有效期</summary>
        <label>维度 JSON<input v-model="dims" placeholder='{"region":"north","channel":"shop"}' /></label>
        <div class="fields">
          <label>生效时间<input v-model="from" type="datetime-local" /></label
          ><label>失效时间<input v-model="until" type="datetime-local" /></label>
        </div>
      </details>
      <p class="hint">
        {{
          submit
            ? '稿件仅进入 sandbox 审批流程，投稿人不能自审。'
            : queue
              ? '提交后可在任务列表查看处理进度。'
              : '确认后将直接发布到所选空间，影响后续问答。'
        }}
      </p>
      <p v-if="error" role="alert" class="danger">{{ error }}</p>
      <footer>
        <button type="button" :disabled="busy" @click="emit('close')">取消</button
        ><button class="primary" :disabled="busy || reading">{{ busy ? '正在处理…' : action }}</button>
      </footer>
    </form></Modal
  >
</template>
