export interface DomainTheme {
  key: string
  name: string
  description: string
}

/**
 * 九大主题域来自客户提供的《九大主题域示例含义1(1).xlsx》。
 * 该文件是数据概念模型口径；51 个领域自身的 2.4 业务领域清单没有主题域字段，
 * 因此无法按原始字段直接归类。这里按领域的主要管理对象/职责取“主主题域”作展示分组，
 * 仅用于领域总览；跨主题域是领域业务的正常现象，不改变领域自身资产属性。
 */
export const DOMAIN_THEMES: DomainTheme[] = [
  {
    key: 'participant',
    name: '参与人',
    description: '与我公司有联络、有利害关系或需要保留信息的参与者，包括客户、同业机构、监管机构和内部组织岗位。',
  },
  {
    key: 'product',
    name: '产品',
    description: '公司向成员单位及集团外客户提供的金融服务或有形货物，是能够带来实际或潜在收益的产品。',
  },
  {
    key: 'agreement',
    name: '协议',
    description: '两个或以上当事人之间潜在或实际的约定，用于明确与协议目的相关的规则和义务。',
  },
  {
    key: 'account',
    name: '账户',
    description: '记录和监控货币及非货币数量变化的储存分类，用于满足资金收付与核算需要。',
  },
  {
    key: 'resource',
    name: '资源项',
    description: '公司拥有、管理、使用或关心的有价值有形及无形资源，不包含其他八类主题域的内容。',
  },
  {
    key: 'event',
    name: '事件',
    description: '公司为实现业务目标或执行业务而发生、或需要保留记录的事情。',
  },
  {
    key: 'channel',
    name: '渠道',
    description: '公司或第三方拥有的产品服务、客户沟通、市场营销和产品销售途径。',
  },
  {
    key: 'medium',
    name: '介质',
    description: '获取系统访问权限所需的身份标识及相关认证信息，如 UKey、操作员卡、数字证书。',
  },
  {
    key: 'direction',
    name: '业务方向',
    description: '开展经营须遵循的法律法规、行业规范，以及相关决策、计划和提升调整方案。',
  },
]

const DOMAINS_BY_THEME: Record<string, string[]> = {
  参与人: ['同业机构管理', '客户管理', '机构管理', '人力管理', '评级授信'],
  产品: ['产品管理', '定价管理'],
  协议: ['非融资性保函', '法律事务', '债券承销', '自营贷款', '买方信贷', '委托贷款', '票据承兑'],
  账户: ['清算管理', '对公存款', '存放同业', '账户管理', '结算管理'],
  资源项: ['审计管理', '采购管理', '财务管理', '管理会计', '会计核算', '办公综合', '保密管理', '数智管理'],
  事件: ['票据交易', '外汇交易', '同业拆借', '融智咨询', '信用鉴证', '债券投资', '基金投资', '票据贴现', '同业存单', '债券质押式回购'],
  渠道: ['营销管理', '品牌管理'],
  介质: ['信息科技管理'],
  业务方向: ['资金统筹管理', '信用风险', '市场风险', '操作风险', '合规风险', '国别风险', '声誉风险', '纪检管理', '战略管理', '党建管理', '公司治理'],
}

export const DOMAIN_THEME_ASSIGNMENTS: Record<string, string> = Object.fromEntries(
  Object.entries(DOMAINS_BY_THEME).flatMap(([theme, domains]) => domains.map((domain) => [domain, theme])),
)

export const UNASSIGNED_DOMAIN_THEME = '未归类'

export function domainThemeName(domainName?: string | null): string {
  return DOMAIN_THEME_ASSIGNMENTS[String(domainName || '').trim()] || UNASSIGNED_DOMAIN_THEME
}

export function domainThemeByName(name?: string | null): DomainTheme | undefined {
  return DOMAIN_THEMES.find((theme) => theme.name === name)
}
