import { computed, ref } from 'vue'

export interface FavoriteAsset {
  id: string
  name: string
  domain: string
}

const KEY = 'eam.favorites'

function load(): FavoriteAsset[] {
  try {
    const value = JSON.parse(localStorage.getItem(KEY) || '[]')
    return Array.isArray(value) ? value.filter(item => item && typeof item.id === 'string') : []
  } catch {
    return []
  }
}

export const favorites = ref<FavoriteAsset[]>(load())
export const favoriteIds = computed(() => new Set(favorites.value.map(item => item.id)))

function save(next: FavoriteAsset[]) {
  favorites.value = next
  localStorage.setItem(KEY, JSON.stringify(next))
}

export function toggleFavorite(asset: { id: unknown; name?: unknown; domain?: unknown }) {
  const id = String(asset.id)
  if (favoriteIds.value.has(id)) save(favorites.value.filter(item => item.id !== id))
  else save([{ id, name: String(asset.name ?? id), domain: String(asset.domain ?? '') }, ...favorites.value].slice(0, 12))
}

export function isFavorite(id: unknown) {
  return favoriteIds.value.has(String(id))
}
