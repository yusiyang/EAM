const svgCache = new Map<string, string>()

export async function fetchErDiagramSvg(topic: string): Promise<string> {
  const key = String(topic || '').trim()
  const cached = svgCache.get(key)
  if (cached) return cached
  const response = await fetch(`${import.meta.env.BASE_URL}er-drawio/${encodeURIComponent(key)}.svg`)
  if (!response.ok) throw new Error(`未找到「${key}」的领域ER图资源（${response.status}）`)
  const text = await response.text()
  svgCache.set(key, text)
  return text
}

export interface CroppedErObjectSvg {
  markup: string
  width: number
  height: number
}

/** 把领域 ER 图的 SVG 裁到指定业务对象方框，并保留原始 data-cell-id 供点击定位。 */
export function cropErObjectSvg(svgText: string, nodeId: string, padding = 10): CroppedErObjectSvg | null {
  const cleaned = svgText
    .replace(/^\s*<\?xml[^>]*\?>\s*/i, '')
    .replace(/^\s*<!DOCTYPE[^>]*>\s*/i, '')
  const document = new DOMParser().parseFromString(cleaned, 'image/svg+xml')
  if (document.getElementsByTagName('parsererror').length) return null
  const root = document.documentElement
  const viewBox = (root.getAttribute('viewBox') || '').trim().split(/[\s,]+/).map(Number)
  let viewX = 0
  let viewY = 0
  if (viewBox.length === 4 && viewBox.every((value) => Number.isFinite(value)) && viewBox[2] > 0 && viewBox[3] > 0) {
    viewX = viewBox[0]
    viewY = viewBox[1]
  }
  const group = Array.from(document.getElementsByTagName('g'))
    .find((element) => element.getAttribute('data-cell-id') === nodeId)
  if (!group) return null
  const rect = group.getElementsByTagName('rect')[0]
  const width = Number(rect?.getAttribute('width') || 0)
  const height = Number(rect?.getAttribute('height') || 0)
  if (!(width > 0) || !(height > 0)) return null
  const x = Number(rect?.getAttribute('x') || 0)
  const y = Number(rect?.getAttribute('y') || 0)
  const cropWidth = width + padding * 2
  const cropHeight = height + padding * 2
  const crop = `${x - padding} ${y - padding} ${cropWidth} ${cropHeight}`
  const start = cleaned.search(/<svg\b/i)
  const end = start >= 0 ? cleaned.indexOf('>', start) + 1 : -1
  if (start < 0 || end <= start) return null
  let rootTag = cleaned.slice(start, end).replace(/\s(?:x|y|overflow)="[^"]*"/g, '')
  if (rootTag.endsWith('/>')) rootTag = `${rootTag.slice(0, -2)}>`
  rootTag = rootTag.replace(/>$/, ` x="${viewX}" y="${viewY}" overflow="hidden">`)
  const innerSvg = `${cleaned.slice(0, start)}${rootTag}${cleaned.slice(end)}`
  return {
    markup: [
      `<svg class="bo-er-crop-svg" xmlns="http://www.w3.org/2000/svg" viewBox="${crop}" preserveAspectRatio="xMidYMid meet" focusable="false">`,
      innerSvg,
      '</svg>',
    ].join(''),
    width: cropWidth,
    height: cropHeight,
  }
}
