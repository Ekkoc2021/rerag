<script setup lang="ts">
import { computed, ref } from 'vue'
import { design, requirements } from './design'
import { download } from './model'
const scene = ref(0)
const selected = computed(() => requirements[scene.value])
const allowed = ref(true)
const hasSource = ref(true)
const conflict = ref(false)
const generated = ref(false)
const steps = computed(() => design(selected.value.kind, allowed.value, hasSource.value, conflict.value, generated.value))
const predicted = ref('')
const plan = ref('')
</script>
<template>
  <section>
    <div class="tabs">
      <button v-for="(s,i) in requirements" :key="s.kind" :aria-pressed="i===scene" @click="scene=i;predicted=''">{{ s.title }}</button>
    </div>
    <p class="kicker">需求评审 · 本地设计推演</p><h2>{{ selected.ask }}</h2>
    <p>先选你认为可靠的数据源，再核对推演。此处是设计练习，实际问答另看专线业务实操。</p>
    <div class="tabs"><button v-for="s in requirements" :key="s.kind" :aria-pressed="predicted===s.kind" @click="predicted=s.kind">{{ s.proof }}</button></div>
    <div v-if="predicted" class="hint" :class="{caution:predicted!==selected.kind}">{{ predicted===selected.kind ? '选对了。尝试让证据失效，观察终态。' : '该材料不能证明用户所问。需要'+selected.proof+'。' }}</div>
  </section>
  <div class="columns">
    <section>
      <h3>改变一个条件</h3>
      <label><input type="checkbox" v-model="allowed">具备访问权限</label>
      <label><input type="checkbox" v-model="hasSource">必要证据齐全</label>
      <label><input type="checkbox" v-model="conflict">有效来源相互矛盾</label>
      <label v-if="scene!==1"><input type="checkbox" v-model="generated">使用模型生成说明</label>
      <p>每次只改一项。观察哪一个节点之后不再继续。真实系统还需处理超时、限流和撤回。</p>
      <a class="text" href="#books/theory08">补课 · 为什么用两路召回？</a>
    </section>
    <section aria-live="polite">
      <h3>推演路径 · {{ steps.length }} 步</h3>
      <div v-for="(step,i) in steps" :key="i" class="node" :class="{blocked:step.stop}">
        <b>{{ i+1 }}　{{ step.name }}</b><small>{{ step.note }}</small>
      </div>
    </section>
  </div>
  <section><h3>写一份设计决策</h3>
    <p>解释为什么选这个来源、另一种方案会错在哪里、上线后看什么指标。只使用虚构内容。</p>
    <textarea rows="4" v-model="plan" maxlength="3000" placeholder="例如，预约规程只能说明登记流程。查不到工单时……"></textarea>
    <button class="outline" :disabled="!plan.trim()" @click="download('design.json',{scenario:selected.kind,allowed,hasSource,conflict,steps,plan})">导出本次设计</button>
  </section>
</template>
<style scoped>
.node {border-left:2px solid #57b69c;padding:5px 15px 14px;margin-left:7px;position:relative}
.node:before{content:'';width:10px;height:10px;position:absolute;left:-6px;top:13px;background:#159676;border-radius:50%}
.node:first-of-type{margin-top:16px}.node small{display:block}.blocked{border-color:#bd6717;color:#975418}.blocked:before{background:#bd6717}
</style>
