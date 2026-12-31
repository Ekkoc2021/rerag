import { Workflow } from '@lucide/vue'
import Design from './Design.vue'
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
  { id: 'design', name: '系统设计中心', skill: '从一个业务问题出发，选择可信来源，画出交付和拒答的路径。', icon: Workflow, page: Design },
]
