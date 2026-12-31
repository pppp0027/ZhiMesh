<script setup lang="ts">
import { computed, ref, watch } from 'vue'

interface Props {
  name?: string
  label?: string
  host?: string
  iconUrl?: string
  size?: number
}

const props = withDefaults(defineProps<Props>(), {
  name: '',
  label: '',
  host: '',
  iconUrl: '',
  size: 22,
})

const imageFailed = ref(false)

watch(() => [props.iconUrl, props.name, props.label, props.host], () => {
  imageFailed.value = false
})

const identity = computed(() => props.label || props.name || props.host || 'AI')
const accessibleLabel = computed(() => `${identity.value} platform`)
const initials = computed(() => {
  const words = identity.value.trim().split(/[^\p{L}\p{N}]+/u).filter(Boolean)
  if (words.length > 1)
    return `${words[0][0]}${words[1][0]}`.toUpperCase()
  return (words[0] || 'AI').slice(0, 2).toUpperCase()
})

const toneIndex = computed(() => {
  const hash = [...identity.value].reduce((value, character) => ((value * 31) + character.codePointAt(0)!) >>> 0, 0)
  return hash % 5
})

const avatarStyle = computed(() => ({
  '--platform-avatar-size': `${props.size}px`,
}))
</script>

<template>
  <span
    class="platform-avatar"
    :class="`is-tone-${toneIndex}`"
    :style="avatarStyle"
    role="img"
    :aria-label="accessibleLabel"
    :title="host || label || name"
  >
    <img
      v-if="iconUrl && !imageFailed"
      :src="iconUrl"
      alt=""
      loading="lazy"
      @error="imageFailed = true"
    >
    <span v-else aria-hidden="true">{{ initials }}</span>
  </span>
</template>

<style scoped>
.platform-avatar {
  display: inline-flex;
  width: var(--platform-avatar-size);
  height: var(--platform-avatar-size);
  flex: 0 0 var(--platform-avatar-size);
  align-items: center;
  justify-content: center;
  overflow: hidden;
  border: 1px solid var(--zhimesh-border);
  border-radius: 6px;
  font-size: calc(var(--platform-avatar-size) * 0.42);
  font-weight: 600;
  line-height: 1;
  letter-spacing: -0.02em;
}

.platform-avatar.is-tone-0 { background: #f4f4f5; color: #18181b; border-color: #e4e4e7; }
.platform-avatar.is-tone-1 { background: #f1f2f4; color: #27272a; border-color: #e2e4e9; }
.platform-avatar.is-tone-2 { background: #eceef2; color: #334155; border-color: #dce0e8; }
.platform-avatar.is-tone-3 { background: #f3f3f6; color: #3f3f46; border-color: #e4e4ea; }
.platform-avatar.is-tone-4 { background: #ededf0; color: #18181b; border-color: #dedee3; }

:global(.dark) .platform-avatar.is-tone-0 { background: #232328; color: #f4f4f6; border-color: #34343c; }
:global(.dark) .platform-avatar.is-tone-1 { background: #212227; color: #e4e4e7; border-color: #32343c; }
:global(.dark) .platform-avatar.is-tone-2 { background: #1f242d; color: #cbd5e1; border-color: #313846; }
:global(.dark) .platform-avatar.is-tone-3 { background: #26262c; color: #d4d4d8; border-color: #383842; }
:global(.dark) .platform-avatar.is-tone-4 { background: #202025; color: #f4f4f6; border-color: #32323a; }

.platform-avatar img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  padding: 2px;
  background: var(--zhimesh-surface);
}
</style>
