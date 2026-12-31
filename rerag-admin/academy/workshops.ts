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
]
