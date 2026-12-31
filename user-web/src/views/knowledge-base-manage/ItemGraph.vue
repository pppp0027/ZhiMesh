<script setup lang='ts'>
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { NButton, NDivider, NFlex } from 'naive-ui'
import cytoscape from 'cytoscape'
import api from '@/api'
import { t } from '@/locales'

interface Props {
  kbItemUuid: string
}
const props = withDefaults(defineProps<Props>(), {
  kbItemUuid: '',
})
const limit = 100
const loading = ref<boolean>(false)
const vertexCount = ref<number>(0)
const selectedVertex = ref<KnowledgeBase.KbVertex | null>()
const selectedEdge = ref<KnowledgeBase.KbEdge | null>()
const isEmpty = ref<boolean>(false)
const graphContainer = ref<HTMLElement | null>(null)
let cy: any = null
let resizeObserver: ResizeObserver | null = null

async function loadGraph(maxVertexId: number, maxEdgeId: number) {
  if (loading.value)
    return

  if (!props.kbItemUuid)
    return

  loading.value = true
  try {
    cy.$('node').remove()
    cy.$('edge').remove()
    const resp = await api.knowledgeBaseGraph<KnowledgeBase.KbItemGraphResp>(props.kbItemUuid, maxVertexId, maxEdgeId, limit)
    vertexCount.value = resp.data.vertices.length
    const nodes = resp.data.vertices.map((item) => {
      return { group: 'nodes', data: item }
    })
    const edges = resp.data.edges.map((item) => {
      return { group: 'edges', data: { source: `${item.startId}`, target: `${item.endId}`, ...item } }
    })
    renderGraph(nodes, edges)
  } finally {
    loading.value = false
  }
}

watch(() => props.kbItemUuid, (nextUuid, previousUuid) => {
  if (!nextUuid || nextUuid === previousUuid)
    return
  nextTick(() => loadGraph(Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER))
})

onMounted(() => {
  nextTick(() => {
    initCy()
    if (graphContainer.value) {
      resizeObserver = new ResizeObserver(() => requestAnimationFrame(resizeGraph))
      resizeObserver.observe(graphContainer.value)
    }
    loadGraph(Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER)
  })
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  cy?.destroy()
  cy = null
})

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
  relayout()
  isEmpty.value = cy.elements().length === 0
}

function relayout() {
  if (!cy)
    return
  const isMobile = window.matchMedia('(max-width: 767px)').matches
  const options = {
    name: 'cose',
    // Called on `layoutready`
    ready() { },
    // Called on `layoutstop`
    stop() { },
    // Whether to animate while running the layout
    // true : Animate continuously as the layout is running
    // false : Just show the end result
    // 'end' : Animate with the end result, from the initial positions to the end positions
    animate: !isMobile,
    // Easing of the animation for animate:'end'
    animationEasing: undefined,
    // The duration of the animation for animate:'end'
    animationDuration: undefined,
    animateFilter(_node: any, _i: any) { return true },
    // The layout animates only after this many milliseconds for animate:true
    // (prevents flashing on fast runs)
    animationThreshold: 250,
    refresh: 20,
    // Whether to fit the network view after when done
    fit: true,
    padding: 30,
    boundingBox: undefined,
    nodeDimensionsIncludeLabels: false,
    randomize: false,
    componentSpacing: 40,
    nodeRepulsion(_node: any) { return 2048 },
    nodeOverlap: 4,
    idealEdgeLength(_edge: any) { return isMobile ? 48 : 32 },
    edgeElasticity(_edge: any) { return 32 },
    nestingFactor: 1.2,
    gravity: 1,
    numIter: 1000,
    initialTemp: 1000,
    coolingFactor: 0.99,
    minTemp: 1.0,
  }
  const layout = cy.layout(options)
  layout.run()
}

function resizeGraph() {
  if (!cy || !graphContainer.value || graphContainer.value.clientWidth === 0)
    return
  cy.resize()
  if (cy.elements().length > 0)
    cy.fit(undefined, 28)
}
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
        <NDivider title-placement="left">
          {{ t('workflow.entity') }}
        </NDivider>
        <div>{{ selectedVertex.id }}</div>
        <NDivider title-placement="left">
          {{ t('workflow.nameLabel') }}
        </NDivider>
        <div>{{ selectedVertex.name }}</div>
        <NDivider title-placement="left">
          {{ t('workflow.descriptionLabel') }}
        </NDivider>
        <div>{{ selectedVertex.description }}</div>
      </NFlex>
      <NFlex v-if="selectedEdge" vertical>
        <NDivider title-placement="left">
          {{ t('workflow.relation') }}
        </NDivider>
        <div>{{ selectedEdge.id }}</div>
        <NDivider title-placement="left">
          {{ t('workflow.descriptionLabel') }}
        </NDivider>
        <div>{{ selectedEdge.description }}</div>
      </NFlex>
    </div>
  </div>
</template>
