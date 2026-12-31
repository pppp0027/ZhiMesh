<script setup lang='ts'>
import { computed, onMounted, ref, watch } from 'vue'
import { NAvatar, NButton, NCard, NCarousel, NEmpty, NFlex, NFloatButton, NIcon, NImage, NImageGroup, NInput, NList, NListItem, NPagination, NSpin, NTag, NThing, NTooltip, useDialog, useLoadingBar, useMessage } from 'naive-ui'
import { useRouter } from 'vue-router'
import { ArrowDown, ArrowUp, Reload } from '@vicons/ionicons5'
import DrawDetailFuncBar from './DrawDetailFuncBar.vue'
import { useAuthStore, useDrawStore, useGalleryStore } from '@/store'
import { useBasicLayout } from '@/hooks/useBasicLayout'
import NoPic from '@/assets/no_pic.png'
import { calcImageUrls, emptyDraw } from '@/utils/functions'
import api from '@/api'
import { t } from '@/locales'
import { openDeleteDialog } from '@/utils/dialog'
import { getAvatarPoolUrl, getUserAvatarUrl } from '@/utils/avatar'
const props = withDefaults(defineProps<Props>(), {
  drawUuid: '',
  fromPageType: '',
})
const emit = defineEmits<Emit>()
const router = useRouter()
const dialog = useDialog()
const drawStore = useDrawStore()
const authStore = useAuthStore()
const galleryStore = useGalleryStore()
const ms = useMessage()
const { isMobile } = useBasicLayout()
const loading = ref<boolean>(false)
const loadingBar = useLoadingBar()
const currentDrawUuid = ref<string>('')
const currentDraw = ref<Chat.Draw>(emptyDraw())
const comments = ref<Chat.DrawComment[]>([])
const currentPage = ref<number>(1)
const totalPage = ref<number>(0)
const defaultImageHeight = ref<number>(600)
const newComment = ref<string>('')
const submitting = ref<boolean>(false)

interface Props {
  drawUuid: string
  fromPageType: string
}
interface Emit {
  (e: 'drawDeleted', uuid: string, prompt: string): void
  (e: 'hide'): void
}
function handleDelDraw(uuid: string, prompt: string) {
  openDeleteDialog(dialog, {
    title: `${t('draw.deleteDrawConfirm')}「${prompt.substring(0, 11)}」?`,
    content: t('draw.deleteDrawContent'),
    positiveText: t('common.delete'),
    negativeText: t('common.cancel'),
    onPositiveClick: async () => {
      try {
        await api.drawDel<boolean>(uuid)
        drawStore.deleteDraw(uuid)
        emit('drawDeleted', uuid, prompt)
      } catch (error: any) {
        ms.error(error?.message || t('common.wrong'))
        return false
      }
    },
  })
}

async function handleSetPublic(uuid: string, isPublic: boolean) {
  const ret = await api.drawSetPublic<Chat.Draw>(uuid, isPublic)
  if (ret) {
    calcImageUrls(ret.data)
    drawStore.setPublic(uuid, isPublic)
    galleryStore.setPublic(ret.data)
    currentDraw.value.isPublic = ret.data.isPublic
    ms.warning(t('draw.publicAccessChanged', { status: isPublic ? t('draw.publicAccessEnabled') : t('draw.publicAccessDisabled') }))
  }
}

async function fetchDrawInfo() {
  if (loading.value || !currentDrawUuid.value)
    return

  loading.value = true
  loadingBar.start()
  try {
    const res = await api.fetchDraw<Chat.Draw>(currentDrawUuid.value)
    if (res.data)
      assignNewToCurrentDraw(res.data)
  } finally {
    loading.value = false
    loadingBar.finish()
  }
}

async function fetchComments() {
  const { data } = await api.fetchDrawComments<PageResponse>(currentDrawUuid.value, 1, 10)
  if (data) {
    comments.value = data.records
    currentPage.value = data.current
    totalPage.value = data.pages
  }
}

async function fetchPrev() {
  console.log('fetch prev', currentDrawUuid.value)
  try {
    let resp
    switch (props.fromPageType) {
      case 'mineInChat':
        resp = await api.fetchOlderMineDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'mineInGallery':
        resp = await api.fetchNewerMineDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'starred':
        resp = await api.fetchNewerStarredDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'public':
        resp = await api.fetchNewerPublicDraw<Chat.Draw>(currentDrawUuid.value)
        break
    }
    if (resp && resp.data)
      assignNewToCurrentDraw(resp.data)
    else
      ms.info(t('draw.noPrevious'))
  } catch (e) {
    console.error(e)
  }
}

async function fetchNext() {
  console.log('fetch next', currentDrawUuid.value)
  try {
    let resp
    switch (props.fromPageType) {
      case 'mineInChat':
        resp = await api.fetchNewerMineDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'mineInGallery':
        resp = await api.fetchOlderMineDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'starred':
        resp = await api.fetchOlderStarredDraw<Chat.Draw>(currentDrawUuid.value)
        break
      case 'public':
        resp = await api.fetchOlderPublicDraw<Chat.Draw>(currentDrawUuid.value)
        break
    }
    if (resp && resp.data)
      assignNewToCurrentDraw(resp.data)
    else
      ms.info(t('draw.noNext'))
  } catch (e) {
    console.error(e)
  }
}

function assignNewToCurrentDraw(newDraw: Chat.Draw) {
  currentDraw.value = newDraw
  currentDrawUuid.value = currentDraw.value.uuid
  calcImageUrls(currentDraw.value)
  fetchComments()
}

async function handleSubmit() {
  if (!authStore.checkLoginOrShow())
    return

  if (submitting.value)
    return

  submitting.value = true
  try {
    const resp = await api.drawCommentAdd<Chat.DrawComment>(currentDraw.value.uuid, newComment.value)
    if (resp && resp.data)
      comments.value.push(resp.data)
  } catch (error: any) {
    ms.error(error.message)
  } finally {
    submitting.value = false
  }
}

function openDrawTab() {
  router.replace({
    name: 'Draw',
  })
  emit('hide')
}

const submitDisable = computed(() => newComment.value.trim().length < 3 || submitting.value)

onMounted(() => {
  defaultImageHeight.value = Math.max(window.innerHeight - 150, defaultImageHeight.value)
})

watch(
  () => props.drawUuid,
  (newVal) => {
    if (newVal) {
      currentDrawUuid.value = newVal
      fetchDrawInfo()
    }
  },
  { immediate: true },
)
</script>

<template>
  <div>
    <div class="flex flex-wrap">
      <NFlex justify="center" class="grow">
        <template v-if="loading">
          <NSpin size="medium">
            <template #icon>
              <NIcon>
                <Reload />
              </NIcon>
            </template>
          </NSpin>
        </template>
        <template v-else>
          <template v-if="currentDraw.uuid === drawStore.loadingUuid && currentDraw.processStatus === 2">
            <NEmpty :description="`${t('draw.errorPrefix')}${currentDraw.processStatusRemark}`" />
          </template>
          <template
            v-else-if="currentDraw.uuid !== drawStore.loadingUuid && (!currentDraw.imageUrls || currentDraw.imageUrls.length === 0)"
          >
            <NEmpty :description="t('draw.imageNotFound')" />
          </template>
          <template v-else-if="currentDraw.imageUuids && currentDraw.imageUuids.length > 0">
            <NImageGroup>
              <NFlex justify="center">
                <NCarousel dot-placement="bottom" :style="`height:${defaultImageHeight}px;max-width:1000px;`">
                  <template v-for="imageUrl in currentDraw.imageUrls" :key="imageUrl">
                    <NImage
                      v-if="imageUrl && currentDraw.uuid !== drawStore.loadingUuid"
                      :style="`height:${defaultImageHeight}px`" :src="`${imageUrl}?token=${authStore.token}`"
                      :fallback-src="NoPic" object-fit="cover"
                    />
                  </template>
                  <template #dots="{ total, currentIndex, to }">
                    <ul class="custom-dots">
                      <li
                        v-for="index of total" :key="index" :class="{ ['is-active']: currentIndex === index - 1 }"
                        @click="to(index - 1)"
                      />
                    </ul>
                  </template>
                </NCarousel>
              </NFlex>
            </NImageGroup>
          </template>
        </template>
      </NFlex>
      <div class="flex flex-col w-full max-w-[400px]">
        <div>
          <DrawDetailFuncBar :draw="currentDraw" @set-public="handleSetPublic" @del-draw="handleDelDraw" />
        </div>
        <NCard :title="t('draw.comment')" size="small" class="mt-6">
          <NFlex vertical>
            <div :style="`max-height: ${defaultImageHeight / 2}px`" class="overflow-y-auto">
              <NList hoverable>
                <NListItem v-for="comment in comments" :key="comment.uuid">
                  <NThing content-style="margin-top: 10px;">
                    <template #description>
                      <NFlex style="margin-top: 4px" justify="space-between" align="center">
                        <NTag :bordered="false" style="background: transparent">
                          {{ comment.userName }}
                          <template #avatar>
                            <NAvatar
                              :src="getUserAvatarUrl(comment.userUuid)"
                              :fallback-src="getAvatarPoolUrl(comment.userUuid || comment.userName)"
                              size="large"
                            />
                          </template>
                        </NTag>
                        <div class="text-xs draw-comment-time">
                          {{ comment.createTime }}
                        </div>
                      </NFlex>
                    </template>
                    {{ comment.remark }}
                  </NThing>
                </NListItem>
              </NList>
            </div>
            <NFlex justify="end">
              <NPagination
                v-show="comments.length > 0" v-model:page="currentPage" :page-count="totalPage"
                :page-slot="5"
              />
            </NFlex>
            <NInput
              v-model:value="newComment" class="mt-3" type="textarea" :placeholder="t('draw.commentPlaceholder')" :autosize="{
                minRows: 2,
              }"
            />
            <div class="flex items-center justify-between">
              <NButton type="primary" text @click="openDrawTab">
                {{ t('draw.drawSame') }}
              </NButton>
              <NButton type="primary" secondary :disabled="submitDisable" :loading="submitting" @click="handleSubmit">
                {{ t('common.submit') }}
              </NButton>
            </div>
          </NFlex>
        </NCard>
      </div>
    </div>
    <NTooltip trigger="hover" placement="left">
      <template #trigger>
        <NFloatButton
          :right="isMobile ? 15 : 490" :top="defaultImageHeight / 2" position="fixed"
          class="draw-nav-float-btn" @click="fetchPrev"
        >
          <NIcon>
            <ArrowUp />
          </NIcon>
        </NFloatButton>
      </template>
      {{ t('draw.previousDraw') }}
    </NTooltip>
    <NTooltip trigger="hover" placement="left">
      <template #trigger>
        <NFloatButton
          :right="isMobile ? 15 : 490" :top="defaultImageHeight / 2 + 50" position="fixed"
          class="draw-nav-float-btn" @click="fetchNext"
        >
          <NIcon>
            <ArrowDown />
          </NIcon>
        </NFloatButton>
      </template>
      {{ t('draw.nextDraw') }}
    </NTooltip>
  </div>
</template>

<style scoped>
.draw-comment-time {
  color: var(--zhimesh-text-3);
}

.draw-nav-float-btn {
  border: 1px solid var(--zhimesh-border);
  background: var(--zhimesh-surface);
  color: var(--zhimesh-text-2);
  box-shadow: var(--zhimesh-shadow-soft);
}

.custom-dots {
  display: flex;
  margin: 0;
  padding: 12px 0;
  position: absolute;
  bottom: 6px;
  left: 20px;
}

.custom-dots li {
  display: inline-block;
  width: 10px;
  height: 6px;
  margin: 0 3px;
  border-radius: 999px;
  background-color: rgba(255, 255, 255, 0.55);
  transition: width 0.25s ease, background-color 0.25s ease;
  cursor: pointer;
}

.custom-dots li.is-active {
  width: 28px;
  background: #ffffff;
}
</style>
