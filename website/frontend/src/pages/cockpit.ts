import { api, segment, user, type Domain } from '../api'
import { domainLabels, label } from '../ui'

export const dimensions: Record<string,string> = { domain:'架构域', business:'业务域', organization:'所属组织', age:'投产年限', classification:'密级', adaptation:'信创适配', maturity:'成熟度' }
export const metrics: Record<string,string> = { total:'基线资产', open:'未关闭风险 · 全组织', pending:'待审批工单', risk:'关联风险记录', high:'高及重大风险资产', due:'待梳理资产', adapted:'信创已适配', secret:'涉密资产', added:'本月新增', retired:'本月退役' }
export const charts: Record<string,string> = { domain:'架构分类', maturity:'成熟度分布', trend:'月度新增与退役', riskType:'风险资产占比', adaptation:'信创适配分布', classification:'密级分布' }
export const blocks: Record<string,string> = { ...metrics, quick:'快捷操作', favorites:'我的收藏', ...charts, details:'重点资产明细' }
export const shortcuts = [
  ['资产台账','/modeling?tab=755'], ['建模画布','/modeling?tab=761'], ['架构全景','/modeling?tab=738'], ['ER 图纸','/er?tab=diagrams'],
  ['统计与导出','/reports?tab=summary'], ['资产统计','/modeling?tab=745'], ['风险报表','/reports?tab=risks'], ['风险预警','/workbench?tab=risks'],
  ['审批待办','/workbench?tab=pending'], ['治理进度','/workbench?tab=progress'], ['我的操作','/workbench?tab=history'], ['消息通知','/workbench?tab=messages'],
  ['业务架构','/business'], ['应用架构','/it?domain=APPLICATION'], ['数据架构','/it?domain=DATA'], ['技术架构','/it?domain=TECHNOLOGY'], ['集成架构','/it?domain=INTEGRATION'],
  ['新建资产','/modeling?new=1'], ['我的草稿','/modeling?tab=drafts'], ['审计','/admin?tab=audit']
]
export function permitted(to:string) {
  const role = user.value?.role
  if (to.startsWith('/admin')) return role === 'ADMIN'
  if (to.includes('new=') || to.includes('drafts')) return role === 'ADMIN' || role === 'DESIGNER'
  return true
}
export function available(key:string) { return key !== 'pending' || ['ADMIN','REVIEWER'].includes(user.value?.role || '') }
export interface Tile { key:string; width:number }
export interface Folder { id:string; name:string; parent:string }
export interface Bookmark { name:string; to:string; folder:string }
export interface Workspace { layout:Tile[]; groups:Folder[]; links:Bookmark[] }
export interface View { name:string; filters:Record<string,string> }
export interface Summary {
  options:Record<string,string[]>; charts:Record<string,Record<string,number>>; metrics:Record<string,number>
  rows:{id:string; name:string; code:string; domain:Domain; business:string; risks:number; high:boolean; due:boolean; updated:string; added:string; retired:string}[]
  matches:number; asOf:string; baseline:string
}
export const tile = (key:string):Tile => ({ key, width:key in metrics ? 1 : key in charts ? 2 : 4 })
export const defaults = () => {
  const list = Object.keys(blocks).filter(available).map(tile)
  for (const t of list) {
    if (t.key === 'added' || t.key === 'retired' || (t.key === 'total' && !available('pending'))) t.width = 2
  }
  return list
}
export const assetLink = (row:{id:unknown; domain:string}) => row.domain === 'BUSINESS' ? `/modeling?tab=738&asset=${segment(String(row.id))}` : `/it?domain=${segment(row.domain)}&asset=${segment(String(row.id))}`
export const text = (key:string, value:string) => key === 'domain' ? domainLabels[value as Domain] || value : key === 'riskType' ? label(value) : value
export const percent = (n:number,total:number) => total ? `${(100*n/total).toFixed(1)}%` : '—'
export const viewPath = '/workbench/preferences/cockpit', workspacePath = '/workbench/preferences/workspace'
export async function readWorkspace():Promise<Workspace> {
  const w = await api<Partial<Workspace>>(workspacePath)
  return { layout:w.layout?.filter(t => Object.hasOwn(blocks,t.key) && [1,2,3,4].includes(t.width)) || defaults(), groups:w.groups || [],
    links:(w.links || []).filter(l => shortcuts.some(([,to]) => to === l.to) || /^\/(er\/diagrams\/[\w-]+|modeling\?tab=738&asset=[\w-]+|it\?domain=(APPLICATION|DATA|TECHNOLOGY|INTEGRATION)&asset=[\w-]+)$/.test(l.to)) }
}
export async function readViews() { return (await api<{views?:View[]}>(viewPath)).views || [] }
