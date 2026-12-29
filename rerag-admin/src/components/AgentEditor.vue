<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  backends,
  expansions,
  preview,
  strategies,
  tabs,
  versions,
  type Governance,
  type Kind,
  type Agent,
} from '../agents'
import Modal from './Modal.vue'

const props = defineProps<{ kind: Kind; source: string; data: Governance; busy: boolean; error: string }>()
const emit = defineEmits<{ close: []; save: [id: string, item: object] }>()
const { catalog, allowedModels } = props.data
const id = ref(props.source.split('@')[0] || '')
const name = ref(catalog[props.kind][props.source]?.name || '')
const model = ref({ ...catalog.models[props.source] })
if (props.kind === 'models' && !props.source)
  model.value = { name: '', model: allowedModels[0], temperature: 0.1, maxTokens: 2048 }
const text = ref(
  catalog.prompts[props.source]?.text ||
    '你是 {{agent}}，面向{{audience}}。用简短的句子回答，优先解释核心概念。',
)
const agent = ref<Agent>({
  ...(catalog.agents[props.source] ?? {
    name: '',
    audience: '初学者',
    modelRef: '',
    promptRef: '',
    strategy: 'RERAG',
    expansion: 'NONE',
    backend: 'ELASTICSEARCH',
  }),
})
const rendered = computed(() =>
  preview(props.kind === 'agents' ? catalog.prompts[agent.value.promptRef]?.text || '' : text.value, {
    name: props.kind === 'agents' ? name.value || '智能体名称' : '课程助手',
    audience: agent.value.audience,
  }),
)
function save() {
  const item =
    props.kind === 'models'
      ? { ...model.value }
      : props.kind === 'prompts'
        ? { text: text.value }
        : { ...agent.value }
  emit('save', id.value, { ...item, name: name.value })
}
watch(
  () => agent.value.strategy,
  (s) => {
    if (s === 'NAIVE' && agent.value.backend.startsWith('GRAPH_')) agent.value.backend = 'ELASTICSEARCH'
  },
)
</script>
<template>
  <Modal :title="(source ? '新版本 · ' : '新建') + tabs[kind]" :busy="busy" @close="emit('close')">
    <form @submit.prevent="save">
      <fieldset :disabled="busy">
        <div class="fields">
          <label
            >标识<input
              v-model.trim="id"
              :readonly="!!source"
              required
              pattern="[a-z][a-z0-9_\-]{0,39}"
              placeholder="如 course-tutor"
              title="小写字母开头，允许小写字母、数字、下划线和短横线，最多 40 个字符"
          /></label>
          <label
            >显示名称<input v-model.trim="name" required maxlength="60" placeholder="如 课程助手"
          /></label>
        </div>
        <template v-if="kind === 'models'">
          <label
            >服务端模型<select v-model="model.model" required>
              <option v-for="value in allowedModels" :key="value">{{ value }}</option>
            </select></label
          >
          <div class="fields">
            <label
              >温度<input
                v-model.number="model.temperature"
                type="number"
                required
                min="0"
                max="1"
                step="0.01"
            /></label>
            <label
              >输出上限（Token）<input
                v-model.number="model.maxTokens"
                type="number"
                required
                min="512"
                max="8192"
            /></label>
          </div>
          <small>温度越低，输出越稳定。保存后需测试连接，模型地址和密钥由服务端管理。</small>
        </template>
        <template v-else-if="kind === 'prompts'">
          <label>提示词正文<textarea v-model.trim="text" rows="6" required maxlength="1500" /></label>
          <small v-pre
            >仅支持 {{ agent }} 和
            {{ audience }}。请勿填写密钥或个人信息。此处仅调整最终回答的表达方式。</small
          >
        </template>
        <template v-else>
          <label>面向人群<input v-model.trim="agent.audience" required maxlength="60" /></label>
          <label
            >模型版本<select v-model="agent.modelRef" required>
              <option disabled value="">请选择模型</option>
              <option v-for="m in versions(catalog.models)" :key="m.ref" :value="m.ref">
                {{ m.name }} · {{ m.ref }} {{ catalog.checks[m.ref]?.ok ? '' : '（待验证）' }}
              </option>
            </select></label
          >
          <label
            >提示词版本<select v-model="agent.promptRef" required>
              <option disabled value="">请选择提示词</option>
              <option v-for="p in versions(catalog.prompts)" :key="p.ref" :value="p.ref">
                {{ p.name }} · {{ p.ref }}
              </option>
            </select></label
          >
          <div class="fields">
            <label
              >问答策略<select v-model="agent.strategy">
                <option v-for="v in strategies" :key="v">{{ v }}</option>
              </select></label
            >
            <label
              >查询扩展<select v-model="agent.expansion">
                <option v-for="v in expansions" :key="v">{{ v }}</option>
              </select></label
            >
          </div>
          <label
            >检索后端<select v-model="agent.backend">
              <option
                v-for="v in backends"
                :key="v"
                :disabled="agent.strategy === 'NAIVE' && v.startsWith('GRAPH_')"
              >
                {{ v }}
              </option>
            </select></label
          >
        </template>
        <div v-if="kind !== 'models' && rendered">
          <small>{{ kind === 'prompts' ? '示例预览' : '表达要求预览' }}</small>
          <pre>{{ rendered }}</pre>
        </div>
        <small v-if="source">从 {{ source }} 创建新版本，已发布的配置会继续生效。</small>
        <p v-if="error" class="warning" role="alert">{{ error }}</p>
        <div class="actions">
          <button type="button" @click="emit('close')">取消</button
          ><button type="submit" class="primary">保存版本</button>
        </div>
      </fieldset>
    </form>
  </Modal>
</template>
