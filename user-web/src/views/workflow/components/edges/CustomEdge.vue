<script lang="ts" setup>
import type { EdgeProps, Position } from '@vue-flow/core'
import { EdgeLabelRenderer, getBezierPath, useVueFlow } from '@vue-flow/core'
import type { CSSProperties } from 'vue'
import { computed } from 'vue'
import { SvgIcon } from '@/components/common'

interface CustomEdgeProps<T = any> extends EdgeProps<T> {
  id: string
  sourceX: number
  sourceY: number
  targetX: number
  targetY: number
  sourcePosition: Position
  targetPosition: Position
  data: T
  markerEnd: string
  style?: CSSProperties
}

const props = defineProps<CustomEdgeProps>()

const { removeEdges } = useVueFlow()

const path = computed(() => getBezierPath(props))
</script>

<script lang="ts">
export default {
  inheritAttrs: false,
}
</script>

<template>
  <path :id="id" :style="style" class="vue-flow__edge-path" :d="path[0]" :marker-end="markerEnd" />

  <EdgeLabelRenderer>
    <div
      :style="{
        pointerEvents: 'all',
        position: 'absolute',
        transform: `translate(-50%, -50%) translate(${path[1]}px,${path[2]}px)`,
      }"
      class="nodrag nopan"
    >
      <button type="button" class="edgebutton" aria-label="Remove edge" @click="removeEdges(id)">
        <SvgIcon icon="ri:close-line" />
      </button>
    </div>
  </EdgeLabelRenderer>
</template>

<style scoped>
.edgebutton {
  display: grid;
  width: 22px;
  height: 22px;
  padding: 0;
  place-items: center;
  border: 1px solid var(--zhimesh-border);
  border-radius: 999px;
  background: var(--zhimesh-surface);
  color: var(--zhimesh-text-2);
  font-size: 13px;
  box-shadow: var(--zhimesh-shadow-light);
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, background-color 0.15s ease;
}

.edgebutton:hover {
  border-color: var(--zhimesh-danger);
  color: var(--zhimesh-danger);
  background: var(--zhimesh-surface);
}
</style>
