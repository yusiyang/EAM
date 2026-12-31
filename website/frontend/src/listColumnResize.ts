import { computed, onBeforeUnmount, ref, watch, type Ref } from 'vue'

export interface ListColumnSpec<T extends string = string> {
  key: T
  min: number
  max: number
}

export function clampNumber(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value))
}

const wideCharacter = /[\u2e80-\u9fff\uf900-\ufaff\uff00-\uff60\u3000-\u303f]/

/** 估算一段文本占用的字宽，中文按 1em、大写字母/数字按 0.62em、其余字符按 0.52em。 */
export function textUnits(value: string): number {
  let units = 0
  for (const character of value) {
    if (wideCharacter.test(character)) units += 1
    else if (/[A-Z0-9]/.test(character)) units += 0.62
    else units += 0.52
  }
  return units
}

export function percentileUnits(values: string[], ratio = 0.9): number {
  const lengths = values.map(textUnits).filter((value) => value > 0).sort((a, b) => a - b)
  if (!lengths.length) return 0
  return lengths[Math.min(lengths.length - 1, Math.floor((lengths.length - 1) * ratio))]
}

/**
 * 目录列表的列宽状态：
 * - 未手动调整时根据当前数据和容器宽度计算默认列宽；
 * - 拖拽表头分隔线后保存到本地，按模型/页签分别记忆；
 * - 双击分隔线或聚焦后按 Home 恢复默认。
 */
export function useResizableColumns<T extends string>(options: {
  storageKey: () => string
  wrapRef: Ref<HTMLElement | null>
  columns: readonly ListColumnSpec<T>[]
  computeAuto: (available: number) => Record<T, number>
  /** 伸缩列：调整其他列时自动补偿，保证表格始终填满容器且不产生右側空白。 */
  flexKey?: T
}) {
  const storagePrefix = 'eam:model-list-widths:'
  const containerWidth = ref(0)
  const manual = ref<Record<string, number> | null>(null)
  const resizing = ref<T | ''>('')
  let observer: ResizeObserver | null = null
  let stopDrag: (() => void) | null = null

  function readStored(): Record<string, number> | null {
    try {
      const raw = window.localStorage.getItem(storagePrefix + options.storageKey())
      if (!raw) return null
      const parsed = JSON.parse(raw) as Record<string, unknown>
      if (!parsed || typeof parsed !== 'object') return null
      const widths: Record<string, number> = {}
      for (const column of options.columns) {
        const value = Number(parsed[column.key])
        if (Number.isFinite(value) && value > 0) widths[column.key] = clampNumber(value, column.min, column.max)
      }
      return Object.keys(widths).length ? widths : null
    } catch {
      return null
    }
  }

  function loadStored() {
    manual.value = readStored()
  }

  function persist() {
    try {
      const key = storagePrefix + options.storageKey()
      if (manual.value) window.localStorage.setItem(key, JSON.stringify(manual.value))
      else window.localStorage.removeItem(key)
    } catch {
      // 本地存储不可用时只影响列宽记忆，不影响拖拽与列表展示。
    }
  }

  function observe(element: HTMLElement | null) {
    observer?.disconnect()
    observer = null
    if (!element) {
      containerWidth.value = 0
      return
    }
    containerWidth.value = element.clientWidth
    if (typeof ResizeObserver === 'undefined') return
    observer = new ResizeObserver(() => {
      containerWidth.value = element.clientWidth
    })
    observer.observe(element)
  }

  watch(options.storageKey, loadStored, { immediate: true })
  watch(options.wrapRef, observe, { immediate: true, flush: 'post' })
  onBeforeUnmount(() => {
    observer?.disconnect()
    stopDrag?.()
  })

  const autoWidths = computed<Record<T, number>>(() => options.computeAuto(containerWidth.value))
  const widths = computed<Record<T, number>>(() => {
    const auto = autoWidths.value
    const result = {} as Record<T, number>
    for (const column of options.columns) {
      const value = manual.value?.[column.key] ?? auto[column.key] ?? column.min
      result[column.key] = clampNumber(Number(value), column.min, column.max)
    }
    return result
  })
  const tableWidth = computed(() => {
    const total = options.columns.reduce((sum, column) => sum + widths.value[column.key], 0)
    return Math.max(containerWidth.value, total)
  })

  function startResize(key: T, event: PointerEvent) {
    if (event.button !== 0) return
    const column = options.columns.find((item) => item.key === key)
    if (!column) return
    event.preventDefault()
    event.stopPropagation()
    stopDrag?.()
    const startX = event.clientX
    const startWidth = widths.value[key]
    const baseTotal = tableWidth.value
    resizing.value = key
    const onMove = (moveEvent: PointerEvent) => {
      applyWidth(key, startWidth + moveEvent.clientX - startX, baseTotal)
    }
    const onEnd = () => {
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onEnd)
      window.removeEventListener('pointercancel', onEnd)
      if (resizing.value === key) resizing.value = ''
      stopDrag = null
      persist()
    }
    stopDrag = onEnd
    window.addEventListener('pointermove', onMove)
    window.addEventListener('pointerup', onEnd)
    window.addEventListener('pointercancel', onEnd)
  }

  function applyWidth(key: T, rawValue: number, total = tableWidth.value) {
    const column = options.columns.find((item) => item.key === key)
    if (!column) return
    let next = clampNumber(Math.round(rawValue), column.min, column.max)
    const nextWidths: Record<string, number> = { ...(manual.value || widths.value), [key]: next }
    const flexKey = options.flexKey
    if (flexKey && flexKey !== key) {
      const flexColumn = options.columns.find((item) => item.key === flexKey)
      if (flexColumn) {
        const otherTotal = options.columns.reduce((sum, item) => {
          if (item.key === key || item.key === flexKey) return sum
          return sum + (nextWidths[item.key] ?? widths.value[item.key] ?? item.min)
        }, 0)
        nextWidths[flexKey] = Math.round(clampNumber(total - otherTotal - next, flexColumn.min, flexColumn.max))
      }
    } else if (flexKey && flexKey === key) {
      const otherTotal = options.columns.reduce((sum, item) => {
        if (item.key === flexKey) return sum
        return sum + (nextWidths[item.key] ?? widths.value[item.key] ?? item.min)
      }, 0)
      next = clampNumber(Math.max(next, total - otherTotal), column.min, column.max)
      nextWidths[key] = next
    }
    manual.value = nextWidths
  }

  function nudge(key: T, delta: number) {
    const column = options.columns.find((item) => item.key === key)
    if (!column) return
    applyWidth(key, widths.value[key] + delta)
    persist()
  }

  function resetWidths() {
    stopDrag?.()
    manual.value = null
    persist()
  }

  return { widths, tableWidth, resizing, startResize, nudge, resetWidths }
}
