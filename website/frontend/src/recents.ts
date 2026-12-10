import { ref } from 'vue'

export interface RecentAsset {
  id: string
  name: string
  domain: string
}

const KEY = 'eam.recent-assets'

function load(): RecentAsset[] {
  try {
    const value = JSON.parse(localStorage.getItem(KEY) || '[]')
    return Array.isArray(value) ? value.filter(item => item && typeof item.id === 'string') : []
  } catch {
    return []
  }
}

export const recents = ref<RecentAsset[]>(load())

export function remember(asset: { id: unknown; name?: unknown; domain?: unknown }) {
  const id = String(asset.id)
  const next = [{ id, name: String(asset.name ?? id), domain: String(asset.domain ?? '') }, ...recents.value.filter(item => item.id !== id)].slice(0, 6)
  recents.value = next
  localStorage.setItem(KEY, JSON.stringify(next))
}
