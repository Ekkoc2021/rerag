import { Workflow } from '@lucide/vue'
import Design from './Design.vue'
import { Cable } from '@lucide/vue'
import Line from './Line.vue'
import { Route } from '@lucide/vue'
import Walk from './Walk.vue'
import { CodeXml } from '@lucide/vue'
import Extend from './Extend.vue'
import { ChartNoAxesCombined } from '@lucide/vue'
import Incident from './Incident.vue'
import { Mic } from '@lucide/vue'
import Blind from './Blind.vue'
import type { Component } from 'vue'

interface Workshop {
  id: string
  name: string
  skill: string
  icon: Component
  page: Component
}

// One shared order for the portal, sidebar and lesson navigation.
export const workshops: Workshop[] = [
  {
    id: 'design',
    name: '系统设计中心',
    skill: '从一个业务问题出发，选择可信来源，画出交付和拒答的路径。',
    icon: Workflow,
    page: Design,
  },
  {
    id: 'line',
    name: '专线业务实操',
    skill: '从 3 份手册选出证据，核对 18 道题在普通与流式通道上的实际结果。',
    icon: Cable,
    page: Line,
  },
  {
    id: 'walk',
    name: '源码走读',
    skill: '在普通问答、流式生成和工单保护三条路径中定位真实 Java 语句。',
    icon: Route,
    page: Walk,
  },
  {
    id: 'extend',
    name: '二次开发',
    skill: '在页面上制造越权、旧版与冲突，再独立写出可执行的 Java 验收策略。',
    icon: CodeXml,
    page: Extend,
  },
  {
    id: 'incident',
    name: '生产故障复盘',
    skill: '从原始请求查到失败原因，决定怎样止损，再用复测记录核验。',
    icon: ChartNoAxesCombined,
    page: Incident,
  },
  {
    id: 'blind',
    name: '面试盲答',
    skill: '限时回答，接住第二问。用一条原始记录说明自己做过什么，以及结论的边界。',
    icon: Mic,
    page: Blind,
  },
]
