const LEVEL_CLASS: Record<number, string> = { 1: 'lv1', 2: 'lv2', 3: 'lv3', 4: 'lv4' }

export function levelNumber(level?: string | number | null): number | null {
  if (level == null) return null
  const match = String(level).match(/[1-4]/)
  return match ? Number(match[0]) : null
}

export function levelClass(level?: string | number | null): string {
  const n = levelNumber(level)
  return n ? LEVEL_CLASS[n] : 'lv0'
}
