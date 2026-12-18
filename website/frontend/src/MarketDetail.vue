<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, BookOpen, Check, Copy, ShieldCheck, Target } from 'lucide-vue-next'
import { sameId, type Asset } from './api'
import { marketLevelName, parseMarketLevel } from './marketCpc'
import { label, text, time, tone } from './ui'

const props = defineProps<{
  node: Asset
  chain: Asset[]
  parent?: Asset
  children: Asset[]
  category: string
  compact?: boolean
}>()
const emit = defineEmits<{ select: [asset: Asset] }>()

const attrs = computed(() => props.node.attributes || {})
const level = computed(() => parseMarketLevel(attrs.value.marketLevel) ?? Math.max(0, props.chain.length - 1))
const levelText = computed(() => `L${level.value} · ${marketLevelName(level.value)}`)
const parentLevel = computed(() => {
  if (!props.parent) return 0
  const own = parseMarketLevel(props.parent.attributes?.marketLevel)
  if (own != null) return own
  const idx = props.chain.findIndex((c) => sameId(c.id, props.parent!.id))
  return idx >= 0 ? idx : Math.max(0, level.value - 1)
})
function childLevel(kid: Asset): number {
  return parseMarketLevel(kid.attributes?.marketLevel) ?? level.value + 1
}
const dimLabel = computed(() => (props.category === '未分类' ? '未分类' : `${props.category}分类`))
const statusText = computed(() => label(props.node.status))
const statusTone = computed(() => tone(props.node.status))
const updated = computed(() => time(props.node.updatedAt))
const purpose = computed(() => text(attrs.value.purpose))
const definition = computed(() => text(attrs.value.definition))
const scopeText = computed(() => text(attrs.value.scope))
const standard = computed(() => text(attrs.value.standardCode))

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
  <article class="md" :class="{ 'is-compact': compact }">
    <header class="d-head">
      <nav class="d-crumbs" aria-label="分类路径">
        <template v-for="(c, i) in chain" :key="c.id">
          <span v-if="i > 0" class="crumb-sep" aria-hidden="true">›</span>
          <span v-if="i === chain.length - 1" class="crumb is-cur">{{ c.name }}</span>
          <button v-else type="button" class="crumb" @click="emit('select', c)">{{ c.name }}</button>
        </template>
      </nav>
      <div class="d-title-row">
        <h3 class="d-title">{{ node.name }}</h3>
        <span class="d-tag d-tag-lv">{{ levelText }}</span>
        <span class="d-tag d-tag-ok"><i aria-hidden="true"></i>{{ statusText }}</span>
      </div>
      <div class="d-sub">
        <span class="d-code">
          分类编码 <b>{{ node.code }}</b>
          <button
            type="button"
            class="mini-copy"
            :title="copied ? '已复制分类编码' : '复制分类编码'"
            :aria-label="copied ? '已复制分类编码' : '复制分类编码'"
            @click="copyCode"
          >
            <Check v-if="copied" :size="13" aria-hidden="true" />
            <Copy v-else :size="13" aria-hidden="true" />
          </button>
        </span>
        <span class="d-dot" aria-hidden="true">·</span>
        <span>所属维度 <b>{{ dimLabel }}</b></span>
        <span class="d-dot" aria-hidden="true">·</span>
        <span>版本 <b>v{{ node.version }}</b> · {{ updated }}</span>
      </div>
      <div v-if="$slots.actions" class="d-actions"><slot name="actions" /></div>
    </header>

    <div class="d-blocks">
      <article class="d-card d-purpose">
        <div class="d-card-head">
          <span class="d-ico ico-purpose"><Target :size="13" aria-hidden="true" /></span>
          <span class="d-label">业务目的</span>
          <span class="d-en">PURPOSE</span>
        </div>
        <p class="d-text">{{ purpose }}</p>
      </article>
      <div class="d-two">
        <article class="d-card">
          <div class="d-card-head">
            <span class="d-ico ico-def"><BookOpen :size="13" aria-hidden="true" /></span>
            <span class="d-label">业务定义</span>
            <span class="d-en">DEFINITION</span>
          </div>
          <p class="d-text">{{ definition }}</p>
        </article>
        <article class="d-card">
          <div class="d-card-head">
            <span class="d-ico ico-scope"><ShieldCheck :size="13" aria-hidden="true" /></span>
            <span class="d-label">适用范围</span>
            <span class="d-en">SCOPE</span>
          </div>
          <p class="d-text">{{ scopeText }}</p>
        </article>
      </div>
    </div>

    <section class="d-block">
      <div class="d-block-head">
        <h4>分类关系</h4>
        <span class="d-block-sub">上下级层级 · 支持点击跳转</span>
      </div>
      <div class="rel-label">上级分类</div>
      <button v-if="parent" type="button" class="rel-parent" @click="emit('select', parent)">
        <span class="rp-arrow"><ArrowUp :size="14" aria-hidden="true" /></span>
        <span class="rp-main">
          <span class="rp-name">{{ parent.name }}</span>
          <span class="rp-meta">{{ parent.code }} · L{{ parentLevel }} {{ marketLevelName(parentLevel) }}</span>
        </span>
        <span class="rp-go">查看 ›</span>
      </button>
      <div v-else class="rel-none">顶层根节点，无上级分类</div>
      <div class="rel-label rel-label-gap">直接下级 <span class="cnt">{{ children.length }}</span></div>
      <div v-if="children.length" class="kids-grid">
        <button v-for="kid in children" :key="kid.id" type="button" class="kid" @click="emit('select', kid)">
          <span class="rp-arrow"><ArrowDown :size="14" aria-hidden="true" /></span>
          <span class="rp-main">
            <span class="rp-name" :title="kid.name">{{ kid.name }}</span>
            <span class="rp-meta">{{ kid.code }} · L{{ childLevel(kid) }} {{ marketLevelName(childLevel(kid)) }}</span>
          </span>
        </button>
      </div>
      <div v-else class="rel-none">末级分类，暂无下级节点</div>
    </section>

    <section class="d-block">
      <div class="d-block-head">
        <h4>基本信息</h4>
        <span class="d-block-sub">来源与数据口径</span>
      </div>
      <dl class="info-grid">
        <div>
          <dt>分类编码</dt>
          <dd class="mono">{{ node.code }}</dd>
        </div>
        <div>
          <dt>所在层级</dt>
          <dd>{{ levelText }}</dd>
        </div>
        <div>
          <dt>所属维度</dt>
          <dd>{{ dimLabel }}</dd>
        </div>
        <div>
          <dt>上级分类</dt>
          <dd>{{ parent ? parent.name : '—（根节点）' }}</dd>
        </div>
        <div>
          <dt>直接下级</dt>
          <dd>{{ children.length ? children.length + ' 个' : '无（末级分类）' }}</dd>
        </div>
        <div>
          <dt>数据状态</dt>
          <dd><span class="ok-dot" :class="'dot-' + statusTone" aria-hidden="true"></span>{{ statusText }}</dd>
        </div>
        <div>
          <dt>标准编码</dt>
          <dd class="mono">{{ standard }}</dd>
        </div>
        <div>
          <dt>更新时间</dt>
          <dd>{{ updated }}</dd>
        </div>
      </dl>
    </section>

    <p class="d-note">
      口径说明：业务目的、业务定义、适用范围均取自市场模型资产属性原始值（purpose / definition / scope），未作改写；上级与下级关系依据资产「上级分类编码 / 上级分类名称」及隶属关系（PART_OF）解析；客户、渠道、合作方三类维度复用同一套展示逻辑。
    </p>
  </article>
</template>

<style scoped>
.md {
  min-width: 0;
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
.d-tag-lv {
  background: #fdeaea;
  color: #b00000;
}
.d-tag-ok {
  background: #e9f6ee;
  color: #1b7f45;
}
.d-tag-ok i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22a35c;
  display: inline-block;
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
.info-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0;
  margin: 0;
  border: 1px solid var(--line);
  border-radius: 10px;
  overflow: hidden;
  background: #fff;
}
.info-grid > div {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 9px 13px;
  border-bottom: 1px solid var(--line);
  min-width: 0;
}
.info-grid > div:nth-child(odd) {
  border-right: 1px solid var(--line);
}
.info-grid > div:nth-last-child(-n + 2) {
  border-bottom: 0;
}
.info-grid dt {
  flex: none;
  width: 68px;
  font-size: 12px;
  color: var(--muted);
  line-height: 20px;
}
.info-grid dd {
  margin: 0;
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: #333b47;
  line-height: 20px;
  word-break: break-all;
}
.info-grid dd.mono {
  font-family: var(--font-mono);
  font-weight: 600;
  color: #a30000;
  letter-spacing: 0.2px;
}
.ok-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22a35c;
  margin-right: 6px;
  vertical-align: 1px;
}
.ok-dot.dot-danger {
  background: var(--danger);
}
.ok-dot.dot-warning {
  background: var(--warning);
}
.ok-dot.dot-neutral {
  background: #a6afbd;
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

.md.is-compact .d-head {
  padding: 12px 16px;
}
.md.is-compact .d-crumbs {
  font-size: 11.5px;
}
.md.is-compact .d-title {
  font-size: 19px;
  line-height: 26px;
}
.md.is-compact .d-title-row {
  margin-top: 6px;
  gap: 6px 8px;
}
.md.is-compact .d-tag {
  height: 20px;
  font-size: 11px;
  padding: 0 8px;
}
.md.is-compact .d-sub {
  margin-top: 8px;
  font-size: 12px;
  gap: 3px 6px;
}
.md.is-compact .d-actions {
  margin-top: 10px;
}
.md.is-compact .d-blocks {
  padding: 12px 16px 0;
  gap: 10px;
}
.md.is-compact .d-two {
  grid-template-columns: 1fr;
  gap: 10px;
}
.md.is-compact .d-card {
  padding: 11px 13px 12px;
}
.md.is-compact .d-text {
  font-size: 13px;
  line-height: 1.8;
}
.md.is-compact .d-purpose .d-text {
  font-size: 13.5px;
}
.md.is-compact .d-block {
  padding: 14px 16px 0;
}
.md.is-compact .kids-grid {
  grid-template-columns: 1fr;
}
.md.is-compact .rel-parent {
  max-width: none;
}
.md.is-compact .info-grid {
  grid-template-columns: 1fr;
}
.md.is-compact .info-grid > div {
  border-right: 0 !important;
  border-bottom: 1px solid var(--line) !important;
}
.md.is-compact .info-grid > div:last-child {
  border-bottom: 0 !important;
}
.md.is-compact .d-note {
  display: none;
}
.md.is-compact .d-block:last-of-type {
  padding-bottom: 16px;
}
@media (max-width: 1360px) {
  .d-two {
    grid-template-columns: 1fr;
  }
}
</style>
