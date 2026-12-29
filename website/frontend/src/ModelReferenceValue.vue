<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { errorText } from './api'
import { resolveBusinessComponentNames } from './businessComponents'
import {
  componentRoute,
  referenceFallbackRoute,
  referenceRoute,
  referenceTarget,
  referenceTargetLabel,
  referenceTokenLooksValid,
  referenceValueUsable,
  resolveReferenceAsset,
  splitReferenceParts,
} from './modelReference'

const props = withDefaults(defineProps<{
  fieldKey: string
  value: string
  topic?: string
  baseline?: string
}>(), {
  topic: '',
  baseline: '',
})

const router = useRouter()
const target = computed(() => referenceTarget(props.fieldKey))
const label = computed(() => target.value ? referenceTargetLabel(target.value) : '')
const usable = computed(() => Boolean(target.value) && referenceValueUsable(props.value))
const parts = computed(() => usable.value ? splitReferenceParts(props.value) : [])
const busyToken = ref('')
const error = ref('')
let sequence = 0

watch(() => [props.fieldKey, props.value, props.topic], () => {
  sequence += 1
  busyToken.value = ''
  error.value = ''
})

function linkable(token: string): boolean {
  if (!target.value || !referenceTokenLooksValid(token)) return false
  if (target.value.type === 'COMPONENT') return resolveBusinessComponentNames(token).length > 0
  return true
}

function fail(message: string) {
  error.value = message
}

async function openToken(token: string) {
  const currentTarget = target.value
  if (!currentTarget || busyToken.value) return
  error.value = ''
  if (currentTarget.type === 'COMPONENT') {
    const names = resolveBusinessComponentNames(token)
    if (!names.length) return fail(`未找到业务组件：${token}`)
    if (names.length > 1) return fail(`“${token}”对应多个业务组件：${names.join('、')}`)
    await router.push(componentRoute(names[0]))
    return
  }
  const current = ++sequence
  busyToken.value = token
  try {
    const asset = await resolveReferenceAsset(token, currentTarget, {
      topic: props.topic,
      baseline: props.baseline,
    })
    if (current !== sequence) return
    if (!asset) {
      const fallback = referenceFallbackRoute(currentTarget, token)
      if (fallback) {
        await router.push(fallback)
        return
      }
      return fail(`未找到可唯一匹配的${label.value}：${token}`)
    }
    await router.push(referenceRoute(asset, currentTarget))
  } catch (failure) {
    if (current === sequence) fail(errorText(failure))
  } finally {
    if (current === sequence) busyToken.value = ''
  }
}
</script>

<template>
  <span class="model-reference-value" :aria-busy="Boolean(busyToken)">
    <template v-if="usable">
      <template v-for="(part, index) in parts" :key="`${index}:${part.text}`">
        <span v-if="part.kind === 'separator'" class="model-reference-separator">{{ part.text }}</span>
        <button
          v-else-if="linkable(part.text)"
          type="button"
          class="model-reference-token"
          :disabled="Boolean(busyToken)"
          :aria-label="`定位${label}：${part.text}`"
          :title="`点击定位到${label}：${part.text}`"
          @click="openToken(part.text)"
        >{{ part.text }}</button>
        <span v-else class="model-reference-plain">{{ part.text }}</span>
      </template>
    </template>
    <span v-else>{{ value }}</span>
    <span v-if="error" class="model-reference-error" role="alert">{{ error }}</span>
  </span>
</template>

<style scoped>
.model-reference-value {
  display: inline;
}
.model-reference-separator,
.model-reference-plain {
  white-space: pre-wrap;
}
.model-reference-token {
  display: inline;
  max-width: 100%;
  margin: 0;
  padding: 0;
  border: 0;
  border-bottom: 1px dashed #9bb6cf;
  border-radius: 2px;
  background: none;
  color: #2f5f88;
  font: inherit;
  line-height: inherit;
  text-align: left;
  overflow-wrap: anywhere;
  cursor: pointer;
  transition: color 0.14s ease, border-color 0.14s ease, background-color 0.14s ease;
}
.model-reference-token:hover {
  border-bottom-color: #b44b3d;
  background: #fff6f3;
  color: #a33d30;
}
.model-reference-token:focus-visible {
  outline: 2px solid rgba(79, 123, 181, 0.45);
  outline-offset: 1px;
}
.model-reference-token:disabled {
  opacity: 0.55;
  cursor: wait;
}
.model-reference-error {
  display: block;
  margin-top: 2px;
  color: #b42318;
  font-size: 10.5px;
  line-height: 1.45;
}
</style>
