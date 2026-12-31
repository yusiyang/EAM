<script setup lang="ts">
withDefaults(defineProps<{
  purpose?: string
  definition?: string
  scope?: string
  purposeLabel?: string
  definitionLabel?: string
  scopeLabel?: string
  title?: string
  compact?: boolean
}>(), {
  purpose: '',
  definition: '',
  scope: '',
  purposeLabel: '目的',
  definitionLabel: '定义',
  scopeLabel: '范围',
  title: 'PDS',
  compact: false,
})

function shown(value?: string) {
  return value && value.trim() ? value : '—'
}
</script>

<template>
  <section class="pds-section" :class="{ 'is-compact': compact }" aria-label="PDS 核心内容">
    <header class="pds-section-head">
      <span class="pds-section-title">{{ title }}</span>
      <span class="pds-section-sub">核心内容</span>
    </header>
    <div class="pds-grid">
      <article class="pds-item">
        <header class="pds-item-head">
          <span class="pds-mark" aria-hidden="true">P</span>
          <h4>{{ purposeLabel }}</h4>
        </header>
        <p>{{ shown(purpose) }}</p>
      </article>
      <article class="pds-item">
        <header class="pds-item-head">
          <span class="pds-mark" aria-hidden="true">D</span>
          <h4>{{ definitionLabel }}</h4>
        </header>
        <p>{{ shown(definition) }}</p>
      </article>
      <article class="pds-item">
        <header class="pds-item-head">
          <span class="pds-mark" aria-hidden="true">S</span>
          <h4>{{ scopeLabel }}</h4>
        </header>
        <p>{{ shown(scope) }}</p>
      </article>
    </div>
  </section>
</template>

<style scoped>
.pds-section {
  display: grid;
  gap: 10px;
  min-width: 0;
}
.pds-section-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}
.pds-section-title {
  color: #2d3f54;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.08em;
  line-height: 1.4;
}
.pds-section-sub {
  color: #8b99aa;
  font-size: 11px;
  line-height: 1.4;
}
.pds-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  min-width: 0;
}
.pds-item {
  min-width: 0;
  padding: 11px 13px 12px;
  border: 1px solid #e3eaf2;
  border-radius: 10px;
  background: #fbfcfe;
}
.pds-item-head {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  min-width: 0;
}
.pds-mark {
  flex: none;
  display: inline-grid;
  place-items: center;
  width: 18px;
  height: 18px;
  border-radius: 5px;
  background: #eaf2fa;
  color: #3f6791;
  font-size: 10px;
  font-weight: 700;
  line-height: 1;
}
.pds-item h4 {
  margin: 0;
  min-width: 0;
  color: #30465c;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.pds-item p {
  margin: 0;
  color: #40556b;
  font-size: 12.5px;
  line-height: 1.8;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.pds-section.is-compact {
  gap: 7px;
}
.pds-section.is-compact .pds-grid {
  grid-template-columns: minmax(0, 1fr);
  gap: 6px;
}
.pds-section.is-compact .pds-item {
  padding: 8px 10px;
}
.pds-section.is-compact .pds-item p {
  font-size: 12px;
  line-height: 1.7;
}
@media (max-width: 900px) {
  .pds-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
