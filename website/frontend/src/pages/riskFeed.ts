import { shallowRef, watch } from 'vue'
import { getList, user, type RecordRow } from '../api'

export async function allRows(path: string) {
  const rows: RecordRow[] = []
  for (;;) {
    const page = await getList<RecordRow>(`${path}?limit=500&offset=${rows.length}`)
    rows.push(...page)
    if (page.length < 500) return rows
  }
}

export const feed = shallowRef<RecordRow[]>()
const stop = watch(user, (account, _, cleanup) => {
  feed.value = undefined
  if (!account) return
  let active = true, pending = false
  async function refresh() {
    if (pending || document.hidden || location.pathname !== '/workbench' || new URLSearchParams(location.search).get('tab') !== 'risks') return
    pending = true
    try {
      const rows = await allRows('/operations/risks')
      if (active) feed.value = rows
    } catch { /* Keep the last successful snapshot until the next refresh. */ }
    finally { pending = false }
  }
  const timer = window.setInterval(refresh, 30000)
  document.addEventListener('visibilitychange', refresh)
  cleanup(() => { active = false; clearInterval(timer); document.removeEventListener('visibilitychange', refresh) })
}, { immediate: true })
if (import.meta.hot) import.meta.hot.dispose(stop)
