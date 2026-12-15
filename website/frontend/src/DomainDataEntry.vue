<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Plus, RotateCcw, Save } from 'lucide-vue-next'
import { api, errorText, type Data, type Domain } from './api'
import { assetFields, domainTypes } from './fields'
import { domainLabels, label } from './ui'
import FieldEditor from './FieldEditor.vue'

const props = defineProps<{ domain: Domain }>()
const router = useRouter()
const type = ref(domainTypes[props.domain][0] || '')
const code = ref(''), name = ref(''), attributes = ref<Data>({})
const busy = ref(false), feedback = ref(''), failure = ref('')
const types = computed(() => domainTypes[props.domain] || [])
const fields = computed(() => assetFields(props.domain, type.value))
const ready = computed(() => !!type.value && !!code.value.trim() && !!name.value.trim())

function reset() {
  type.value = types.value[0] || ''
  code.value = ''; name.value = ''; attributes.value = {}; feedback.value = ''; failure.value = ''
}
watch(() => props.domain, reset)
watch(type, () => { attributes.value = {}; failure.value = '' })

async function save(openAfter = true) {
  if (!ready.value || busy.value) return
  busy.value = true; failure.value = ''; feedback.value = ''
  try {
    const draft = await api<{ id: string; revision: number }>('/modeling/drafts', {
      method: 'POST',
      body: { domain: props.domain, type: type.value, code: code.value.trim(), name: name.value.trim(), attributes: attributes.value },
    })
    feedback.value = `已保存${domainLabels[props.domain]}草稿（${draft.id.slice(0, 8)}），可继续补充关系并提交评审。`
    if (openAfter) await router.push({ path: '/modeling', query: { tab: 'drafts', draft: draft.id } })
    else { code.value = ''; name.value = ''; attributes.value = {} }
  } catch (error) { failure.value = errorText(error) } finally { busy.value = false }
}
</script>

<template>
  <section class="panel domain-entry">
    <div class="panel-heading">
      <div>
        <h2>{{ domainLabels[domain] }}数据录入</h2>
        <p>选择资产类型并填写基础属性，保存后进入草稿编辑，再通过统一评审流程发布。</p>
      </div>
    </div>
    <form class="detail-body" @submit.prevent="save(true)">
      <div class="form-grid">
        <label class="field">
          <span>资产类型</span>
          <select v-model="type" :disabled="busy">
            <option v-for="item in types" :key="item" :value="item">{{ label(item) }}（{{ item }}）</option>
          </select>
        </label>
        <label class="field">
          <span>资产编码 <span class="required-mark">*</span></span>
          <input v-model.trim="code" maxlength="64" required :disabled="busy" placeholder="如 DATA-001，字母数字开头" />
        </label>
        <label class="field span-all">
          <span>资产名称 <span class="required-mark">*</span></span>
          <input v-model.trim="name" maxlength="200" required :disabled="busy" placeholder="填写资产中文名称" />
        </label>
      </div>
      <FieldEditor v-model="attributes" :fields="fields" :disabled="busy" />
      <p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p>
      <p v-if="feedback" class="feedback success" role="status">{{ feedback }}</p>
      <div class="button-row">
        <button class="button primary" type="submit" :disabled="!ready || busy"><Save :size="16" />{{ busy ? '保存中…' : '保存并打开草稿' }}</button>
        <button class="button" type="button" :disabled="!ready || busy" @click="save(false)"><Plus :size="16" />保存并继续录入</button>
        <button class="button" type="button" :disabled="busy" @click="reset"><RotateCcw :size="16" />清空重置</button>
      </div>
      <p class="muted">当前类型：{{ label(type) }} · 支持录入该架构域下全部类型资产；保存后的草稿可在“建模工作台 → 我的草稿”中继续维护和提交评审。</p>
    </form>
  </section>
</template>
