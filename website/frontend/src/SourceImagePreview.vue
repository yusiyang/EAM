<script setup lang="ts">
import { ref, watch } from 'vue'
import { Minus, Plus, RotateCcw } from 'lucide-vue-next'

const props = defineProps<{
  src: string
  title?: string
  fileName?: string
}>()

const zoom = ref(100)
const setZoom = (value: number) => {
  zoom.value = Math.max(50, Math.min(300, Math.round(value)))
}
watch(() => props.src, () => { zoom.value = 100 })
</script>

<template>
  <div class="sip">
    <div class="sip-toolbar">
      <span class="sip-label"><i aria-hidden="true"></i>本机补充源图 · 上传导入</span>
      <span v-if="fileName" class="sip-file" :title="fileName">{{ fileName }}</span>
      <span class="sip-spacer"></span>
      <div class="sip-zoom" role="group" aria-label="图片缩放">
        <button type="button" class="link" aria-label="缩小图片" title="缩小" @click="setZoom(zoom - 25)"><Minus :size="14" /></button>
        <span>{{ zoom }}%</span>
        <button type="button" class="link" aria-label="放大图片" title="放大" @click="setZoom(zoom + 25)"><Plus :size="14" /></button>
        <button type="button" class="link sip-reset" aria-label="恢复图片原始适配比例" title="恢复到适配宽度" @click="zoom = 100"><RotateCcw :size="13" /></button>
      </div>
    </div>
    <div class="sip-scroll">
      <img :src="src" :alt="`${title || '活动'} 的补充源泳道图`" :style="{ width: `${zoom}%` }" />
    </div>
  </div>
</template>

<style scoped>
.sip { display: grid; gap: 0; border: 1px solid #dbe3ed; border-radius: 9px; overflow: hidden; background: #fff; }
.sip-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding: 7px 10px; border-bottom: 1px solid #e6ebf1; background: #f6f9fc; font-size: 12px; color: #65758b; }
.sip-label { display: inline-flex; align-items: center; gap: 5px; color: #2e6b48; font-weight: 600; }
.sip-label i { display: inline-block; width: 7px; height: 7px; border-radius: 50%; background: #2f9d68; }
.sip-file { max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #74839a; }
.sip-spacer { flex: 1 0 12px; }
.sip-zoom { display: inline-flex; align-items: center; gap: 6px; padding: 2px 6px; border: 1px solid #dfe6ef; border-radius: 6px; background: #fff; font-variant-numeric: tabular-nums; }
.sip-zoom .link { display: inline-grid; place-items: center; width: 22px; height: 22px; padding: 0; border-radius: 4px; color: #53657c; }
.sip-zoom .link:hover { background: #f0f4f9; }
.sip-zoom span { min-width: 38px; text-align: center; }
.sip-reset { margin-left: 2px; }
.sip-scroll { overflow: auto; max-height: 68vh; background: #f4f7fb; padding: 10px; }
.sip-scroll img { display: block; max-width: none; margin: 0 auto; height: auto; background: #fff; box-shadow: 0 1px 4px rgba(31, 48, 70, .08); }
</style>
