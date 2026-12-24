export type SearchOperator = 'eq' | 'ne' | 'contains' | 'not_contains' | 'starts_with' | 'ends_with' | 'empty' | 'not_empty'
export type ConditionJoin = 'AND' | 'OR'

export interface SearchField {
  key: string
  label: string
}

export interface SearchCondition {
  id: string
  field: string
  operator: SearchOperator
  value: string
  join: ConditionJoin
}

export const SEARCH_OPERATORS: { value: SearchOperator; label: string }[] = [
  { value: 'contains', label: '包含' },
  { value: 'not_contains', label: '不包含' },
  { value: 'eq', label: '等于' },
  { value: 'ne', label: '不等于' },
  { value: 'starts_with', label: '开头是' },
  { value: 'ends_with', label: '结尾是' },
  { value: 'empty', label: '为空' },
  { value: 'not_empty', label: '不为空' },
]

/** 当前表格中与“编号 / 名称 / PDS / 层级”对应的基础语义字段。 */
export const PDS_SEARCH_FIELDS: SearchField[] = [
  { key: 'code', label: '编号' },
  { key: 'name', label: '名称' },
  { key: 'purpose', label: 'P（目的）' },
  { key: 'definition', label: 'D（定义）' },
  { key: 'scope', label: 'S（范围）' },
  { key: 'levelLabel', label: '层级' },
]

let conditionSequence = 0
export function newSearchCondition(field = 'code'): SearchCondition {
  conditionSequence += 1
  return { id: `search-${Date.now()}-${conditionSequence}`, field, operator: 'contains', value: '', join: 'AND' }
}

export function conditionHasValue(condition: Pick<SearchCondition, 'operator' | 'value'>): boolean {
  return condition.operator === 'empty' || condition.operator === 'not_empty' || Boolean(String(condition.value || '').trim())
}

export function searchText(value: unknown): string {
  if (Array.isArray(value)) return value.map(searchText).join('、')
  if (value == null) return ''
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value === 'object') return Object.values(value as Record<string, unknown>).map(searchText).join(' ')
  return String(value)
}

/** 日常检索按全文包含；高级语句按从左到右的“与 / 或”组合，所有语句整体再与日常检索取交集。 */
export function matchesModelSearch(values: Record<string, unknown>, query: string, conditions: SearchCondition[] = []): boolean {
  const daily = query.trim().toLowerCase()
  if (daily && !Object.values(values).some((value) => searchText(value).toLowerCase().includes(daily))) return false
  const active = conditions.filter((condition) => condition.field && conditionHasValue(condition))
  if (!active.length) return true
  let result = true
  let first = true
  for (const condition of active) {
    const actual = searchText(values[condition.field]).toLowerCase()
    const expected = String(condition.value ?? '').trim().toLowerCase()
    let matched: boolean
    switch (condition.operator) {
      case 'eq': matched = actual === expected; break
      case 'ne': matched = actual !== expected; break
      case 'not_contains': matched = !actual.includes(expected); break
      case 'starts_with': matched = actual.startsWith(expected); break
      case 'ends_with': matched = actual.endsWith(expected); break
      case 'empty': matched = !actual.trim(); break
      case 'not_empty': matched = Boolean(actual.trim()); break
      default: matched = actual.includes(expected)
    }
    if (first) {
      result = matched
      first = false
    } else if (condition.join === 'OR') {
      result = result || matched
    } else {
      result = result && matched
    }
  }
  return result
}
