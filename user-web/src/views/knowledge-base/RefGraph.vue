<script setup lang='ts'>
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { NButton, NDivider, NFlex } from 'naive-ui'
import cytoscape from 'cytoscape'
import { useKbStore } from '@/store'
import api from '@/api'
import { t } from '@/locales'

interface Props {
  qaRecordUuid: string
}
const props = withDefaults(defineProps<Props>(), {
  qaRecordUuid: '',
})
const kbStore = useKbStore()
const loading = ref<boolean>(false)
const isEmpty = ref<boolean>(false)
const selectedVertex = ref<KnowledgeBase.KbVertex | null>()
const selectedEdge = ref<KnowledgeBase.KbEdge | null>()
const graphRef = ref<KnowledgeBase.QaRecordGraphRef | null>({ edges: [], vertices: [] })
const graphContainer = ref<HTMLElement | null>(null)
let cy: any = null
let resizeObserver: ResizeObserver | null = null

function getAndRenderGraph() {
  graphRef.value = kbStore.getGraphRef(props.qaRecordUuid)
  if (!graphRef.value)
    loadGraph()
  else
    parseAndRender(graphRef.value)
}

function parseAndRender(graphRef: KnowledgeBase.QaRecordGraphRef) {
  cy.$('node').remove()
  cy.$('edge').remove()
  const nodes = graphRef.vertices.map((item) => {
    return { group: 'nodes', data: { id: `${item.id}`, name: item.name, description: item.description } }
  })
  const edges = graphRef.edges.map((item) => {
    return { group: 'edges', data: { id: `${item.id}`, label: `${item.label}`, source: `${item.startId}`, target: `${item.endId}`, description: item.description } }
  })
  renderGraph(nodes, edges)
}

function renderGraph(nodes: any, edges: any) {
  if (nodes.length > 0) {
    cy.add(nodes)
    cy.nodes().on('click', (e: any) => {
      const clickedNode = e.target
      selectedVertex.value = clickedNode.data()
      selectedEdge.value = null
    })
  }
  if (edges.length > 0) {
    cy.add(edges)
    cy.edges().on('click', (e: any) => {
      const clickedNode = e.target
      selectedVertex.value = null
      selectedEdge.value = clickedNode.data()
    })
  }
  nextTick(() => {
    cy.resize()
    relayout()
  })
}

async function loadGraph() {
  const curQaRecordUuid = props.qaRecordUuid
  if (kbStore.isLoadingGraphRef(curQaRecordUuid))
    return

  kbStore.setLoadingGraphRef(curQaRecordUuid, true)
  try {
    const resp = await api.knowledgeBaseGraphRef<KnowledgeBase.KbItemGraphResp>(curQaRecordUuid)
    if (resp.data)
      kbStore.setQaRecordGraphRef(curQaRecordUuid, { ...resp.data })
  } finally {
    kbStore.setLoadingGraphRef(curQaRecordUuid, false)

    // 加载结束后判断是否还停留在加载时的页面，是的话则渲染图形
    if (curQaRecordUuid === props.qaRecordUuid) {
      const loadedRef = kbStore.getGraphRef(curQaRecordUuid)
      if (loadedRef)
        parseAndRender(loadedRef)
    }

    loading.value = kbStore.isLoadingGraphRef(props.qaRecordUuid)
  }
}

function getGraphThemeStyles() {
  const styles = getComputedStyle(document.documentElement)
  const primary = styles.getPropertyValue('--zhimesh-primary').trim() || '#18181b'
  const text = styles.getPropertyValue('--zhimesh-text').trim() || '#111113'
  const text2 = styles.getPropertyValue('--zhimesh-text-2').trim() || '#52525b'
  const surface = styles.getPropertyValue('--zhimesh-surface').trim() || '#ffffff'
  const borderStrong = styles.getPropertyValue('--zhimesh-border-strong').trim() || '#d4d4d8'
  return [
    {
      selector: 'node',
      style: {
        'content': 'data(name)',
        'width': 28,
        'height': 28,
        'background-color': primary,
        'border-width': 2,
        'border-color': surface,
        'color': text,
        'font-size': 11,
        'text-valign': 'bottom',
        'text-margin-y': 6,
        'text-background-color': surface,
        'text-background-opacity': 0.85,
        'text-background-padding': '2px',
        'text-background-shape': 'roundrectangle',
      },
    },
    {
      selector: 'edge',
      style: {
        'width': 1.5,
        'line-color': borderStrong,
        'target-arrow-color': borderStrong,
        'target-arrow-shape': 'triangle',
        'curve-style': 'bezier',
        'color': text2,
        'font-size': 10,
      },
    },
    {
      selector: 'node:selected, edge:selected',
      style: {
        'line-color': primary,
        'target-arrow-color': primary,
        'border-color': primary,
      },
    },
  ]
}

function initCy() {
  const isMobile = window.matchMedia('(max-width: 767px)').matches
  cy = cytoscape({
    container: graphContainer.value,
    elements: [],
    ...(isMobile
      ? {
          minZoom: 0.35,
          maxZoom: 3,
          wheelSensitivity: 0.18,
          boxSelectionEnabled: false,
        }
      : {}),
    style: getGraphThemeStyles() as any,
  })
}

function relayout() {
  if (!cy)
    return
  const isMobile = window.matchMedia('(max-width: 767px)').matches
  const layout = cy.layout(isMobile
    ? {
        name: 'cose',
        animate: false,
        fit: true,
        padding: 28,
        nodeRepulsion: 1800,
        idealEdgeLength: 48,
      }
    : { name: 'cose' })
  layout.run()
  isEmpty.value = cy.elements().length === 0
}

function resizeGraph() {
  if (!cy || !graphContainer.value || graphContainer.value.clientWidth === 0)
    return
  cy.resize()
  if (cy.elements().length > 0)
    cy.fit(undefined, 28)
}

watch(() => props.qaRecordUuid, (nextUuid, previousUuid) => {
  if (!nextUuid || nextUuid === previousUuid)
    return
  nextTick(() => {
    selectedVertex.value = null
    selectedEdge.value = null
    getAndRenderGraph()
  })
})

onMounted(() => {
  nextTick(() => {
    initCy()
    if (graphContainer.value) {
      resizeObserver = new ResizeObserver(() => requestAnimationFrame(resizeGraph))
      resizeObserver.observe(graphContainer.value)
    }
    getAndRenderGraph()
  })
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  cy?.destroy()
  cy = null
})
</script>

<template>
  <div class="zhimesh-graph-layout">
    <div ref="graphContainer" class="zhimesh-graph-canvas relative" aria-label="Knowledge graph">
      <div v-show="isEmpty" class="zhimesh-graph-empty">
        {{ t('common.noData') }}
      </div>
    </div>
    <div class="zhimesh-graph-inspector">
      <div class="zhimesh-graph-toolbar">
        <NButton v-show="!isEmpty" class="zhimesh-graph-action" size="small" :loading="loading" type="info" ghost @click="relayout">
          {{ t('workflow.relayout') }}
        </NButton>
      </div>
      <NFlex v-if="selectedVertex" vertical>
        <NDivider title-placement="center">
          {{ t('workflow.entity') }}
        </NDivider>
        <div>{{ selectedVertex.id }}</div>
        <NDivider title-placement="center">
          {{ t('workflow.nameLabel') }}
        </NDivider>
        <div>{{ selectedVertex.name }}</div>
        <NDivider title-placement="center">
          {{ t('workflow.descriptionLabel') }}
        </NDivider>
        <div>{{ selectedVertex.description }}</div>
      </NFlex>
      <NFlex v-if="selectedEdge" vertical>
        <NDivider title-placement="center">
          {{ t('workflow.relation') }}
        </NDivider>
        <div>{{ selectedEdge.id }}</div>
        <NDivider title-placement="center">
          {{ t('workflow.descriptionLabel') }}
        </NDivider>
        <div>{{ selectedEdge.description }}</div>
      </NFlex>
    </div>
  </div>
</template>
