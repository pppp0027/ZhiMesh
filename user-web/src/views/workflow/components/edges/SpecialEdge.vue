<script setup lang="ts">
import { computed } from 'vue'
import { BaseEdge, EdgeLabelRenderer, getBezierPath } from '@vue-flow/core'
import { type EdgeProps } from '@vue-flow/core'
import { SvgIcon } from '@/components/common'
import { useWfStore } from '@/store'

const props = defineProps<EdgeProps>()
const wfStore = useWfStore()
const path = computed(() => getBezierPath(props))

function removeEdge() {
  const edge = props.data as Workflow.WorkflowEdge
  wfStore.deleteEdge(edge.workflowUuid, props.id)
}
</script>

<script lang="ts">
export default {
  inheritAttrs: false,
}
</script>

<template>
  <BaseEdge :path="path[0]" />

  <EdgeLabelRenderer>
    <div
      :style="{
        pointerEvents: 'all',
        position: 'absolute',
        transform: `translate(-50%, -50%) translate(${path[1]}px,${path[2]}px)`,
      }" class="nodrag nopan"
    >
      <button
        v-show="selected"
        type="button"
        class="special-edge-delete"
        aria-label="Remove edge"
        @click="removeEdge"
      >
        <SvgIcon icon="ri:delete-bin-6-line" />
      </button>
    </div>
  </EdgeLabelRenderer>
</template>

<style scoped>
.special-edge-delete {
  display: grid;
  width: 24px;
  height: 24px;
  padding: 0;
  place-items: center;
  border: 1px solid var(--zhimesh-border);
  border-radius: 999px;
  background: var(--zhimesh-surface);
  color: var(--zhimesh-danger);
  font-size: 13px;
  box-shadow: var(--zhimesh-shadow-light);
  cursor: pointer;
}

.special-edge-delete:hover {
  border-color: var(--zhimesh-danger);
}
</style>
