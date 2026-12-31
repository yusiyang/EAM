<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, BookOpen, Check, Copy, ListTree, ShieldCheck, Target } from 'lucide-vue-next'
import type { Asset, Data } from './api'
import type { ProductStructureSelection } from './productStructureModel'
import { levelClass } from './levels'
import ProductStructure from './ProductStructure.vue'
import { label, text, time } from './ui'

const props = defineProps<{
  node: Asset
  chain: Asset[]
  parent?: Asset
  children: Asset[]
  siblings: Asset[]
  productCount: number
  counts: Map<string, number>
}>()
const emit = defineEmits<{
  select: [asset: Asset]
  'open-structure-detail': [selection: ProductStructureSelection]
}>()

const attrs = computed<Data>(() => props.node.attributes || {})
const isCategory = computed(() => props.node.type === 'PRODUCT_CATEGORY')
const tier = computed(() =>
  isCategory.value
    ? String(attrs.value.productTier || (props.chain.length > 1 ? '产品组' : '产品线'))
    : '基础产品',
)
const level = computed(() => (tier.value === '产品线' ? 1 : tier.value === '产品组' ? 2 : 3))
const levelText = computed(() => `L${level.value} · ${tier.value}`)
const statusText = computed(() => label(props.node.status))
const updated = computed(() => time(props.node.updatedAt))
const purpose = computed(() => text(attrs.value.purpose))
const definition = computed(() => text(attrs.value.definition))
const scopeText = computed(() => text(attrs.value.scope))
const legacyProduct = computed(() => text(attrs.value.legacyProductText))
const remarks = computed(() => text(attrs.value.remarks))

const lineName = computed(() => {
  if (isCategory.value) {
    if (tier.value === '产品线') return props.node.name
    return String(props.parent?.name || attrs.value.productLine || '—')
  }
  return props.chain.length >= 3 ? props.chain[0].name : String(attrs.value.productLine || '—')
})
const groupName = computed(() => {
  if (isCategory.value) return tier.value === '产品组' ? props.node.name : '—'
  return String(props.parent?.name || attrs.value.productGroup || attrs.value.parentName || '—')
})

const categoryNote = computed(() => {
  const synthetic = Boolean(attrs.value.synthetic)
  if (tier.value === '产品线') {
    return synthetic
      ? `「${props.node.name}」为产品线（L1，历史合成分类），下辖 ${props.children.length} 个产品组、共 ${props.productCount} 项基础产品。`
      : `「${props.node.name}」为产品线（L1，产品分类资产），下辖 ${props.children.length} 个产品组、共 ${props.productCount} 项基础产品。`
  }
  return synthetic
    ? `「${props.node.name}」为产品组（L2，历史合成分类），归属产品线「${lineName.value}」，下辖 ${props.children.length} 项基础产品。`
    : `「${props.node.name}」为产品组（L2，产品分类资产），归属产品线「${lineName.value}」，下辖 ${props.children.length} 项基础产品。`
})
const categoryInfo = computed(() => {
  if (!isCategory.value) return undefined
  const purpose = String(attrs.value.purpose || '').trim()
  const definition = String(attrs.value.definition || '').trim()
  const scope = String(attrs.value.scope || '').trim()
  if (!purpose && !definition && !scope) return undefined
  return { purpose, definition, scope }
})
function openStructureDetail(selection: ProductStructureSelection) {
  emit('open-structure-detail', selection)
}

function countOf(a: Asset): number {
  return props.counts.get(String(a.id)) ?? 0
}
function parentMeta(a: Asset): string {
  if (a.type === 'PRODUCT_CATEGORY') {
    const t = String(a.attributes.productTier || '产品线')
    return `L${t === '产品线' ? 1 : 2} · ${t} · ${countOf(a)} 项基础产品`
  }
  return `${a.code} · L3 · 基础产品`
}
function childMeta(a: Asset): string {
  if (a.type === 'PRODUCT_CATEGORY') return `L2 · 产品组 · ${countOf(a)} 项基础产品`
  return `${a.code} · L3 基础产品`
}

const copied = ref(false)
let copyTimer: ReturnType<typeof setTimeout> | undefined
watch(
  () => props.node.id,
  () => {
    copied.value = false
    if (copyTimer) {
      clearTimeout(copyTimer)
      copyTimer = undefined
    }
  },
)
onBeforeUnmount(() => {
  if (copyTimer) clearTimeout(copyTimer)
})
function fallbackCopy(value: string): boolean {
  const area = document.createElement('textarea')
  area.value = value
  area.setAttribute('readonly', '')
  area.style.position = 'fixed'
  area.style.left = '-999px'
  area.style.top = '0'
  document.body.appendChild(area)
  area.select()
  let ok = false
  try {
    ok = document.execCommand('copy')
  } catch {
    ok = false
  }
  document.body.removeChild(area)
  return ok
}
function copyCode() {
  const value = String(props.node.code ?? '')
  if (!value) return
  const done = () => {
    copied.value = true
    if (copyTimer) clearTimeout(copyTimer)
    copyTimer = setTimeout(() => {
      copied.value = false
      copyTimer = undefined
    }, 1600)
  }
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(value).then(done, () => {
      if (fallbackCopy(value)) done()
    })
  } else if (fallbackCopy(value)) {
    done()
  }
}
</script>

<template>
  <article class="md">
    <header class="d-head">
      <nav class="d-crumbs" aria-label="产品分类路径">
        <template v-for="(c, i) in chain" :key="c.id">
          <span v-if="i > 0" class="crumb-sep" aria-hidden="true">›</span>
          <span v-if="i === chain.length - 1" class="crumb is-cur">{{ c.name }}</span>
          <button v-else type="button" class="crumb" @click="emit('select', c)">{{ c.name }}</button>
        </template>
      </nav>
      <div class="d-title-row">
        <h3 class="d-title">{{ node.name }}</h3>
        <span class="d-tag d-tag-lv" :class="levelClass(level)">{{ levelText }}</span>
        <span v-if="isCategory" class="d-tag d-tag-read"><i aria-hidden="true"></i>只读分类</span>
        <span v-else class="d-tag d-tag-ok"><i aria-hidden="true"></i>{{ statusText }}</span>
      </div>
      <div class="d-sub">
        <template v-if="!isCategory">
          <span class="d-code">
            产品编码 <b>{{ node.code }}</b>
            <button
              type="button"
              class="mini-copy"
              :title="copied ? '已复制产品编码' : '复制产品编码'"
              :aria-label="copied ? '已复制产品编码' : '复制产品编码'"
              @click="copyCode"
            >
              <Check v-if="copied" :size="13" aria-hidden="true" />
              <Copy v-else :size="13" aria-hidden="true" />
            </button>
          </span>
          <span class="d-dot" aria-hidden="true">·</span>
          <span>产品线 <b>{{ lineName }}</b></span>
          <span class="d-dot" aria-hidden="true">·</span>
          <span>产品组 <b>{{ groupName }}</b></span>
          <span class="d-dot" aria-hidden="true">·</span>
          <span>版本 <b>v{{ node.version }}</b> · {{ updated }}</span>
        </template>
        <template v-else>
          <span>目录口径 <b>依据产品资产属性合成</b></span>
          <span class="d-dot" aria-hidden="true">·</span>
          <span>下级 <b>{{ children.length }}</b></span>
          <span class="d-dot" aria-hidden="true">·</span>
          <span>基础产品 <b>{{ productCount }}</b> 项</span>
        </template>
      </div>
      <div v-if="$slots.actions" class="d-actions"><slot name="actions" /></div>
    </header>

    <div class="d-blocks">
      <template v-if="isCategory">
        <template v-if="categoryInfo">
          <article class="d-card d-purpose">
            <div class="d-card-head">
              <span class="d-ico ico-purpose"><Target :size="13" aria-hidden="true" /></span>
              <span class="d-label">目的</span>
            </div>
            <p class="d-text">{{ categoryInfo.purpose || '—' }}</p>
          </article>
          <div class="d-two">
            <article class="d-card">
              <div class="d-card-head">
                <span class="d-ico ico-def"><BookOpen :size="13" aria-hidden="true" /></span>
                <span class="d-label">定义</span>
              </div>
              <p class="d-text">{{ categoryInfo.definition || '—' }}</p>
            </article>
            <article class="d-card">
              <div class="d-card-head">
                <span class="d-ico ico-scope"><ShieldCheck :size="13" aria-hidden="true" /></span>
                <span class="d-label">范围（包括/不包括）</span>
              </div>
              <p class="d-text">{{ categoryInfo.scope || '—' }}</p>
            </article>
          </div>
        </template>
        <article v-else class="d-card d-cat">
          <div class="d-card-head">
            <span class="d-ico ico-cat"><ListTree :size="13" aria-hidden="true" /></span>
            <span class="d-label">目录节点说明</span>
          </div>
          <p class="d-text">{{ categoryNote }}</p>
        </article>
      </template>
      <template v-else>
        <article v-if="legacyProduct !== '—'" class="d-card">
          <div class="d-card-head">
            <span class="d-ico ico-def"><BookOpen :size="13" aria-hidden="true" /></span>
            <span class="d-label">对应客户现状表三级产品</span>
          </div>
          <p class="d-text">{{ legacyProduct }}</p>
        </article>
        <article class="d-card d-purpose">
          <div class="d-card-head">
            <span class="d-ico ico-purpose"><Target :size="13" aria-hidden="true" /></span>
            <span class="d-label">目的</span>
          </div>
          <p class="d-text">{{ purpose }}</p>
        </article>
        <div class="d-two">
          <article class="d-card">
            <div class="d-card-head">
              <span class="d-ico ico-def"><BookOpen :size="13" aria-hidden="true" /></span>
              <span class="d-label">定义</span>
            </div>
            <p class="d-text">{{ definition }}</p>
          </article>
          <article class="d-card">
            <div class="d-card-head">
              <span class="d-ico ico-scope"><ShieldCheck :size="13" aria-hidden="true" /></span>
              <span class="d-label">范围（包括/不包括）</span>
            </div>
            <p class="d-text">{{ scopeText }}</p>
          </article>
        </div>
        <article v-if="remarks !== '—'" class="d-card">
          <div class="d-card-head">
            <span class="d-ico ico-cat"><BookOpen :size="13" aria-hidden="true" /></span>
            <span class="d-label">备注</span>
          </div>
          <p class="d-text">{{ remarks }}</p>
        </article>
      </template>
    </div>

    <div v-if="!isCategory" class="d-block">
      <ProductStructure
        :key="`structure:${node.id}`"
        :product="node"
        @open-detail="openStructureDetail"
      />
    </div>

    <section class="d-block">
      <div class="d-block-head">
        <h4>层级关系</h4>
      </div>
      <template v-if="isCategory">
        <div class="rel-label">{{ tier === '产品组' ? '上级产品线' : '上级分类' }}</div>
        <button v-if="parent" type="button" class="rel-parent" @click="emit('select', parent)">
          <span class="rp-arrow"><ArrowUp :size="14" aria-hidden="true" /></span>
          <span class="rp-main">
            <span class="rp-name">{{ parent.name }}</span>
            <span class="rp-meta">{{ parentMeta(parent) }}</span>
          </span>
        </button>
        <div v-else class="rel-none">顶层产品线，无上级分类</div>
        <div class="rel-label rel-label-gap">
          {{ tier === '产品线' ? '下辖产品组' : '下辖基础产品' }} <span class="cnt">{{ children.length }}</span>
        </div>
        <div v-if="children.length" class="kids-grid">
          <button v-for="kid in children" :key="kid.id" type="button" class="kid" @click="emit('select', kid)">
            <span class="rp-arrow"><ArrowDown :size="14" aria-hidden="true" /></span>
            <span class="rp-main">
              <span class="rp-name" :title="kid.name">{{ kid.name }}</span>
              <span class="rp-meta">{{ childMeta(kid) }}</span>
            </span>
          </button>
        </div>
        <div v-else class="rel-none">该分类下暂无节点。</div>
      </template>
      <template v-else>
        <div class="rel-label">上级产品组</div>
        <button v-if="parent" type="button" class="rel-parent" @click="emit('select', parent)">
          <span class="rp-arrow"><ArrowUp :size="14" aria-hidden="true" /></span>
          <span class="rp-main">
            <span class="rp-name">{{ parent.name }}</span>
            <span class="rp-meta">{{ parentMeta(parent) }}</span>
          </span>
        </button>
        <div v-else class="rel-none">未找到上级产品组</div>
        <div class="rel-label rel-label-gap">同级基础产品 <span class="cnt">{{ siblings.length }}</span></div>
        <div v-if="siblings.length" class="kids-grid">
          <button v-for="kid in siblings" :key="kid.id" type="button" class="kid" @click="emit('select', kid)">
            <span class="rp-arrow"><ArrowDown :size="14" aria-hidden="true" /></span>
            <span class="rp-main">
              <span class="rp-name" :title="kid.name">{{ kid.name }}</span>
              <span class="rp-meta">{{ childMeta(kid) }}</span>
            </span>
          </button>
        </div>
        <div v-else class="rel-none">本产品组暂无其他基础产品。</div>
      </template>
    </section>

  </article>
</template>

<style scoped>
.md {
  min-width: 0;
  padding-bottom: 18px;
  color: var(--ink);
}
.d-head {
  padding: 16px 26px 14px;
  background: linear-gradient(180deg, #fff9f9 0%, #fff 92%);
  border-bottom: 1px solid var(--line);
}
.d-crumbs {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px 4px;
  font-size: 12px;
  line-height: 18px;
  color: var(--muted);
}
.crumb {
  border: 0;
  background: none;
  padding: 0 2px;
  font-size: 12px;
  color: var(--muted);
  border-radius: 3px;
  transition: color 0.14s ease;
}
.crumb:hover {
  color: var(--action);
  text-decoration: underline;
}
.crumb.is-cur {
  color: #39414e;
  font-weight: 600;
  padding: 0 2px;
}
.crumb-sep {
  color: #c4cad4;
  font-size: 11px;
}
.d-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
  margin-top: 8px;
}
.d-title {
  margin: 0;
  font-size: 24px;
  font-weight: 700;
  color: #1f2329;
  letter-spacing: 0.3px;
  line-height: 32px;
}
.d-tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 22px;
  padding: 0 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.d-tag-ok {
  background: #e9f6ee;
  color: #1b7f45;
}
.d-tag-ok i,
.d-tag-read i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  display: inline-block;
}
.d-tag-ok i {
  background: #22a35c;
}
.d-tag-read {
  background: #f1f3f6;
  color: #5f6b7a;
}
.d-tag-read i {
  background: #98a3b2;
}
.d-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  margin-top: 10px;
  font-size: 12.5px;
  color: var(--muted);
  line-height: 20px;
}
.d-sub b {
  color: #39414e;
  font-weight: 600;
}
.d-sub .d-code {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  background: #fff;
  border: 1px solid #e7d5d5;
  border-radius: 7px;
  padding: 1px 4px 1px 9px;
  color: var(--muted);
}
.d-sub .d-code b {
  font-family: var(--font-mono);
  font-size: 12.5px;
  color: #a30000;
  letter-spacing: 0.2px;
}
.d-dot {
  color: #c4cad4;
}
.mini-copy {
  border: 0;
  background: none;
  width: 22px;
  height: 22px;
  border-radius: 5px;
  display: grid;
  place-items: center;
  color: #8a94a4;
  padding: 0;
  transition: background-color 0.14s ease, color 0.14s ease;
}
.mini-copy:hover {
  background: #fdeaea;
  color: #b00000;
}
.d-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
.d-blocks {
  padding: 16px 26px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.d-card {
  border: 1px solid var(--line);
  border-radius: 11px;
  padding: 13px 16px 14px;
  background: #fff;
  min-width: 0;
}
.d-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 7px;
}
.d-ico {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  flex: none;
}
.ico-purpose {
  background: #fde7e7;
  color: #b00000;
}
.ico-def {
  background: #e8f0f9;
  color: #356699;
}
.ico-scope {
  background: #e6f5ec;
  color: #1b7f45;
}
.ico-cat {
  background: #f1f3f6;
  color: #5f6b7a;
}
.d-label {
  font-size: 13px;
  font-weight: 700;
  color: #2b313b;
  letter-spacing: 0.3px;
}
.d-en {
  font-size: 10px;
  font-weight: 600;
  color: #a6afbd;
  letter-spacing: 0.8px;
  margin-left: 2px;
  font-family: var(--font-mono);
}
.d-text {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.85;
  color: #3c4453;
  text-align: justify;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.d-purpose {
  border-color: #f6d5d5;
  background: linear-gradient(135deg, #fff5f5 0%, #fffbfb 68%, #fff 100%);
}
.d-purpose .d-label {
  color: #a30000;
}
.d-purpose .d-text {
  color: #3a2c2c;
  font-size: 14px;
}
.d-cat {
  border-color: #e3e7ee;
  background: linear-gradient(135deg, #fafbfc 0%, #fff 72%);
}
.d-cat .d-text {
  color: #3c4453;
  font-size: 13.5px;
}
.d-two {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  align-items: stretch;
}
.d-block {
  padding: 18px 26px 0;
}
.d-block-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 10px;
  padding-bottom: 7px;
  border-bottom: 1px dashed #e8ebf0;
}
.d-block-head h4 {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  color: #23272e;
  position: relative;
  padding-left: 10px;
  line-height: 20px;
  display: block;
}
.d-block-head h4::before {
  content: '';
  position: absolute;
  left: 0;
  top: 4px;
  bottom: 4px;
  width: 3px;
  border-radius: 2px;
  background: var(--action);
}
.d-block-sub {
  font-size: 11.5px;
  color: #8d97a7;
}
.rel-label {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--muted);
  margin-bottom: 6px;
}
.rel-label-gap {
  margin-top: 13px;
}
.cnt {
  display: inline-block;
  min-width: 17px;
  height: 16px;
  line-height: 16px;
  text-align: center;
  padding: 0 5px;
  border-radius: 999px;
  background: #f1f3f6;
  color: #6b7686;
  font-size: 10.5px;
  font-weight: 700;
}
.rel-parent {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  max-width: 520px;
  text-align: left;
  background: #fafbfc;
  border: 1px solid #e6e9ef;
  border-radius: 9px;
  padding: 8px 11px;
  transition: 0.15s;
}
.rel-parent:hover {
  border-color: #e08c8c;
  background: #fff8f8;
  box-shadow: 0 2px 8px rgba(192, 0, 0, 0.07);
}
.rp-arrow {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  background: #fdeaea;
  color: #b00000;
  display: grid;
  place-items: center;
  flex: none;
}
.rp-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.rp-name {
  font-size: 13.5px;
  font-weight: 600;
  color: #2b313b;
  line-height: 19px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rp-meta {
  font-size: 11.5px;
  color: #8d97a7;
  line-height: 16px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rp-go {
  flex: none;
  font-size: 12px;
  color: #a30000;
  font-weight: 600;
  opacity: 0;
  transition: 0.15s;
}
.rel-parent:hover .rp-go,
.rel-parent:focus-visible .rp-go {
  opacity: 1;
}
.rel-none {
  display: flex;
  align-items: center;
  font-size: 12.5px;
  color: #8d97a7;
  background: #fafbfc;
  border: 1px dashed #e2e6ed;
  border-radius: 9px;
  padding: 9px 12px;
  line-height: 18px;
}
.kids-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 8px;
}
.kid {
  display: flex;
  align-items: center;
  gap: 10px;
  text-align: left;
  background: #fff;
  border: 1px solid #e6e9ef;
  border-radius: 9px;
  padding: 8px 11px;
  transition: 0.15s;
  min-width: 0;
}
.kid:hover {
  border-color: #e08c8c;
  background: #fff8f8;
  box-shadow: 0 3px 10px rgba(192, 0, 0, 0.08);
  transform: translateY(-1px);
}
.kid:hover .rp-name {
  color: #a30000;
}
.remark-box {
  margin: 0;
  padding: 10px 12px;
  background: #fffbf5;
  border: 1px solid #f2e3c8;
  border-radius: 9px;
  font-size: 13px;
  line-height: 1.85;
  color: #4a4234;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  text-align: justify;
}
.legacy-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.legacy-tag {
  display: inline-flex;
  align-items: center;
  padding: 3px 9px;
  border-radius: 999px;
  background: #f6f8fa;
  border: 1px solid #e4e9ef;
  color: #45505f;
  font-size: 12px;
  line-height: 18px;
  transition: border-color 0.14s ease, color 0.14s ease, background-color 0.14s ease;
}
.legacy-tag:hover {
  border-color: #e08c8c;
  background: #fff8f8;
  color: #a30000;
}
.d-note {
  margin: 14px 26px 16px;
  font-size: 11.5px;
  color: #96a0ae;
  line-height: 1.8;
  background: #fafbfc;
  border: 1px dashed #e3e7ee;
  border-radius: 8px;
  padding: 8px 12px;
}
@media (max-width: 1360px) {
  .d-two {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 900px) {
  .d-blocks,
  .d-block {
    padding-left: 16px;
    padding-right: 16px;
  }
  .d-head {
    padding: 14px 16px 12px;
  }
  .d-note {
    margin-left: 16px;
    margin-right: 16px;
  }
}
</style>
