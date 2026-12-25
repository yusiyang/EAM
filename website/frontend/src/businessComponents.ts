// 来源：咨询部/08-高阶模型调整1211_V0.71/01-能力模型/预设组件清单V2_1202.xlsx
// Sheet「财务公司业务组件清单」第 2 行表头、第 3 行起共 89 条业务组件。
export interface BusinessComponent {
  seq: number
  category: string
  group: string
  name: string
  description: string
}

export const BUSINESS_COMPONENTS: readonly BusinessComponent[] = [
  {"seq": 1, "category": "市场营销", "group": "渠道管理", "name": "渠道规划", "description": "电子渠道（网银、银企直联、移动端）整体规划与布局"},
  {"seq": 2, "category": "市场营销", "group": "渠道管理", "name": "渠道运营", "description": "电子渠道日常运营、服务响应与体验优化"},
  {"seq": 3, "category": "市场营销", "group": "渠道管理", "name": "渠道安全", "description": "渠道准入控制、交易安全监测与反欺诈"},
  {"seq": 4, "category": "市场营销", "group": "客户管理", "name": "客户信息", "description": "集团成员单位基础信息、股权关系与服务关系管理"},
  {"seq": 5, "category": "市场营销", "group": "客户管理", "name": "客户洞察", "description": "成员单位资金行为分析与业务需求洞察"},
  {"seq": 6, "category": "市场营销", "group": "客户管理", "name": "客户关系管理", "description": "成员单位服务关系维护与综合服务方案定制"},
  {"seq": 7, "category": "市场营销", "group": "客户管理", "name": "客户统一视图", "description": "成员单位存、贷、结、投全景视图"},
  {"seq": 8, "category": "市场营销", "group": "营销管理", "name": "营销管理", "description": "面向成员单位的产品推介、政策宣贯与服务推广"},
  {"seq": 9, "category": "市场营销", "group": "产品", "name": "产品研发", "description": "存款、贷款、结算、票据等产品设计与迭代"},
  {"seq": 10, "category": "市场营销", "group": "产品", "name": "产品目录", "description": "产品目录维护与产品生命周期管理"},
  {"seq": 11, "category": "市场营销", "group": "产品", "name": "产品评价", "description": "产品运行评价与投入产出分析"},
  {"seq": 12, "category": "市场营销", "group": "合作方管理", "name": "合作方管理", "description": "合作银行、同业机构与外部服务商管理"},
  {"seq": 13, "category": "市场营销", "group": "生态及场景", "name": "场景拓展规划", "description": "集团司库、产业链金融等服务场景规划"},
  {"seq": 14, "category": "市场营销", "group": "生态及场景", "name": "生态与场景共建", "description": "与集团财务共享、司库体系及外部平台的场景共建"},
  {"seq": 15, "category": "产品服务", "group": "中间业务", "name": "支付结算", "description": "成员单位之间及对外支付结算、内部转账"},
  {"seq": 16, "category": "产品服务", "group": "中间业务", "name": "债券承销", "description": "成员单位企业债券承销与发行服务"},
  {"seq": 17, "category": "产品服务", "group": "中间业务", "name": "票据承兑", "description": "在获批范围内审核成员单位商业汇票并承兑，办理到期付款"},
  {"seq": 18, "category": "产品服务", "group": "中间业务", "name": "委托贷款", "description": "成员单位之间的委托贷款"},
  {"seq": 19, "category": "产品服务", "group": "中间业务", "name": "代理收付", "description": "代发工资、代收代付等代理收付款服务"},
  {"seq": 20, "category": "产品服务", "group": "中间业务", "name": "财务顾问", "description": "融资顾问、财务顾问与咨询类服务"},
  {"seq": 21, "category": "产品服务", "group": "中间业务", "name": "保函", "description": "为成员单位提供非融资性保函服务"},
  {"seq": 22, "category": "产品服务", "group": "中间业务", "name": "外汇管理", "description": "结售汇、外币存款及跨境资金池（在批准范围内）"},
  {"seq": 23, "category": "产品服务", "group": "中间业务", "name": "信用鉴证", "description": "核验成员单位的资信资料和履约记录，出具信用状况证明"},
  {"seq": 24, "category": "产品服务", "group": "存款", "name": "存款管理", "description": "吸收成员单位本外币存款与存款产品管理"},
  {"seq": 25, "category": "产品服务", "group": "资金", "name": "存单管理", "description": "管理定期存款凭证的登记、保管、到期兑付与注销"},
  {"seq": 26, "category": "产品服务", "group": "资金", "name": "拆借", "description": "在获批范围内与同业办理短期无担保拆入、拆出及到期结算"},
  {"seq": 27, "category": "产品服务", "group": "资金", "name": "存放同业", "description": "将财务公司资金存放于同业机构，管理期限、余额与利息"},
  {"seq": 28, "category": "产品服务", "group": "资金", "name": "资金池管理", "description": "集团资金归集、下拨、收支两条线与资金计划"},
  {"seq": 29, "category": "产品服务", "group": "资金", "name": "债券质押式回购", "description": "在获准范围内以债券质押融入或融出资金，管理质押与到期交收"},
  {"seq": 30, "category": "产品服务", "group": "融资", "name": "贷款", "description": "向成员单位发放自营贷款、循环贷款与专项贷款"},
  {"seq": 31, "category": "产品服务", "group": "融资", "name": "保理", "description": "成员单位应收账款保理"},
  {"seq": 32, "category": "产品服务", "group": "融资", "name": "贴现", "description": "票据贴现业务受理与审核"},
  {"seq": 33, "category": "产品服务", "group": "融资", "name": "授信管理", "description": "成员单位统一授信、额度核定与集中度管控"},
  {"seq": 34, "category": "产品服务", "group": "融资", "name": "买方信贷", "description": "供应链金融、买方信贷等围绕集团产业链的融资服务"},
  {"seq": 35, "category": "产品服务", "group": "融资", "name": "贷后管理", "description": "贷后检查、风险分类与不良资产处置"},
  {"seq": 36, "category": "产品服务", "group": "投资", "name": "投资管理", "description": "基金、债券等投资业务的投前、中、后管理"},
  {"seq": 37, "category": "产品服务", "group": "投资", "name": "交易管理", "description": "基金、债券等投资业务的实际交易"},
  {"seq": 38, "category": "产品服务", "group": "基础组件", "name": "账户管理", "description": "账户体系、账户结构与账户生命周期"},
  {"seq": 39, "category": "产品服务", "group": "基础组件", "name": "协议管理", "description": "服务协议、合同模板与协议履约管理"},
  {"seq": 40, "category": "产品服务", "group": "基础组件", "name": "介质与认证", "description": "数字证书、UKey、银企直联认证与权限控制"},
  {"seq": 41, "category": "产品服务", "group": "基础组件", "name": "参数管理", "description": "业务参数、费率参数与系统参数配置"},
  {"seq": 42, "category": "产品服务", "group": "基础组件", "name": "抵质押品", "description": "抵质押品评估、登记与价值重估"},
  {"seq": 43, "category": "产品服务", "group": "基础组件", "name": "汇率管理", "description": "维护各币种汇率、报价来源与生效时间，支持交易和折算"},
  {"seq": 44, "category": "产品服务", "group": "基础组件", "name": "利率管理", "description": "维护存贷款等业务的利率、计息规则与生效日期"},
  {"seq": 45, "category": "产品服务", "group": "基础组件", "name": "费率管理", "description": "维护各项业务的收费标准、计费规则与优惠条件"},
  {"seq": 46, "category": "产品服务", "group": "基础组件", "name": "税率管理", "description": "维护适用税率、计税口径与生效日期，支持业务计税"},
  {"seq": 47, "category": "资源管理", "group": "风险管理", "name": "组合风险管理", "description": "成员单位信贷资产组合与集中度管理"},
  {"seq": 48, "category": "资源管理", "group": "风险管理", "name": "市场风险管理", "description": "利率、汇率等市场风险识别与对冲"},
  {"seq": 49, "category": "资源管理", "group": "风险管理", "name": "信用风险管理", "description": "成员单位信用评级、授信风险与资产质量管控"},
  {"seq": 50, "category": "资源管理", "group": "风险管理", "name": "操作风险管理", "description": "操作风险识别、评估与控制措施"},
  {"seq": 51, "category": "资源管理", "group": "风险管理", "name": "国别风险", "description": "识别和监测涉外业务的国家或地区风险，管理风险敞口与限额"},
  {"seq": 52, "category": "资源管理", "group": "风险管理", "name": "合规风险", "description": "识别业务违规风险，评估影响并跟踪事件处置与整改"},
  {"seq": 53, "category": "资源管理", "group": "风险管理", "name": "风险评估模型管理", "description": "评级模型与风险计量模型的开发、验证与管理"},
  {"seq": 54, "category": "资源管理", "group": "风险管理", "name": "风险预警", "description": "风险指标监测、预警规则与处置跟踪"},
  {"seq": 55, "category": "资源管理", "group": "人力资源管理", "name": "机构管理", "description": "内设机构、岗位编制与职责管理"},
  {"seq": 56, "category": "资源管理", "group": "人力资源管理", "name": "党工团管理", "description": "党建、工会与共青团工作管理"},
  {"seq": 57, "category": "资源管理", "group": "人力资源管理", "name": "员工管理", "description": "员工档案、薪酬绩效与职业发展管理"},
  {"seq": 58, "category": "资源管理", "group": "人力资源管理", "name": "教育培训", "description": "培训计划、课程与执业资格管理"},
  {"seq": 59, "category": "资源管理", "group": "财务", "name": "财务预算", "description": "预算编制、执行控制与预算分析"},
  {"seq": 60, "category": "资源管理", "group": "财务", "name": "管理会计", "description": "成本核算、多维盈利分析与内部考核"},
  {"seq": 61, "category": "资源管理", "group": "财务", "name": "税务管理", "description": "税务申报、税务筹划与发票管理"},
  {"seq": 62, "category": "资源管理", "group": "财务", "name": "固定资产管理", "description": "自有固定资产台账、折旧与处置管理"},
  {"seq": 63, "category": "资源管理", "group": "资产负债", "name": "流动性管理", "description": "流动性缺口、备付与应急安排管理"},
  {"seq": 64, "category": "资源管理", "group": "资产负债", "name": "资产负债管理", "description": "资产负债结构、久期与资本管理"},
  {"seq": 65, "category": "资源管理", "group": "资产负债", "name": "定价管理", "description": "内部资金转移定价与市场化定价管理"},
  {"seq": 66, "category": "资源管理", "group": "资产负债", "name": "监管指标监测", "description": "资本充足率、流动性比例等监管指标的监测与预警"},
  {"seq": 67, "category": "业务支持", "group": "综合支持管理", "name": "战略管理", "description": "战略规划、目标分解与执行跟踪"},
  {"seq": 68, "category": "业务支持", "group": "综合支持管理", "name": "重要实物管理", "description": "重要凭证、印章等实物资产管理"},
  {"seq": 69, "category": "业务支持", "group": "综合支持管理", "name": "品牌管理", "description": "品牌形象、标识与宣传管理"},
  {"seq": 70, "category": "业务支持", "group": "综合支持管理", "name": "科技管理", "description": "信息系统规划、项目建设与运维管理"},
  {"seq": 71, "category": "业务支持", "group": "综合支持管理", "name": "数智管理", "description": "数据标准、数据质量与数据资产目录"},
  {"seq": 72, "category": "业务支持", "group": "综合支持管理", "name": "办公管理", "description": "公文、会议、印章与日常办公事务管理"},
  {"seq": 73, "category": "业务支持", "group": "综合支持管理", "name": "法律管理", "description": "合同审查、诉讼与法律事务管理"},
  {"seq": 74, "category": "业务支持", "group": "综合支持管理", "name": "审计", "description": "内部审计计划、项目实施与整改跟踪"},
  {"seq": 75, "category": "业务支持", "group": "综合支持管理", "name": "公司治理", "description": "管理治理机构议事、决策授权与决议执行，留存治理记录"},
  {"seq": 76, "category": "业务支持", "group": "综合支持管理", "name": "保密", "description": "对涉密资料和业务信息分级，管理查阅、传递与泄露事件处置"},
  {"seq": 77, "category": "业务支持", "group": "综合支持管理", "name": "关联交易管理", "description": "集团关联交易识别、审批与披露管理"},
  {"seq": 78, "category": "业务支持", "group": "综合支持管理", "name": "安全保障", "description": "生产安全、网络安全与业务连续性保障"},
  {"seq": 79, "category": "业务支持", "group": "综合支持管理", "name": "内控合规", "description": "内控体系、合规审查与制度管理"},
  {"seq": 80, "category": "业务支持", "group": "综合支持管理", "name": "采购管理", "description": "集中采购、供应商管理与合同执行"},
  {"seq": 81, "category": "业务支持", "group": "综合支持管理", "name": "档案管理", "description": "业务档案、会计档案与电子档案管理"},
  {"seq": 82, "category": "业务支持", "group": "综合支持管理", "name": "纪检监察", "description": "纪检监察、问责与廉洁从业管理"},
  {"seq": 83, "category": "业务支持", "group": "运营支撑管理", "name": "反洗钱", "description": "客户身份识别、可疑交易监测与报送"},
  {"seq": 84, "category": "业务支持", "group": "运营支撑管理", "name": "黑名单管理", "description": "制裁名单、风险名单的维护与命中处置"},
  {"seq": 85, "category": "业务支持", "group": "运营支撑管理", "name": "集中运营管理", "description": "集中作业、业务受理与运营质量管理"},
  {"seq": 86, "category": "业务支持", "group": "运营支撑管理", "name": "监管报送", "description": "监管报表报送、口径管理与数据治理"},
  {"seq": 87, "category": "业务支持", "group": "运营支撑管理", "name": "会计核算", "description": "账务处理、科目管理与对账管理"},
  {"seq": 88, "category": "业务支持", "group": "运营支撑管理", "name": "清算", "description": "支付清算、清算差额与差错处理"},
  {"seq": 89, "category": "业务支持", "group": "运营支撑管理", "name": "头寸管理", "description": "资金头寸预报、调度与缺口管理"},
]

export const businessComponentByName: ReadonlyMap<string, BusinessComponent> = new Map(
  BUSINESS_COMPONENTS.map((component) => [component.name, component]),
)

/** 现有能力/领域数据中少量旧称、简称到预设业务组件清单的明确对应关系。 */
export const BUSINESS_COMPONENT_ALIASES: Readonly<Record<string, string[]>> = {
  存款: ['存款管理'],
  账户: ['账户管理'],
  结算账户: ['账户管理'],
  资金集中管理: ['资金池管理'],
  现金管理: ['资金池管理'],
  产品定价: ['定价管理'],
  利率定价: ['定价管理'],
  投资组合: ['投资管理'],
  数据资产管理: ['数智管理'],
  票据: ['票据承兑', '贴现'],
}

export function resolveBusinessComponentNames(name: string): string[] {
  const token = name.trim()
  if (!token) return []
  if (businessComponentByName.has(token)) return [token]
  return BUSINESS_COMPONENT_ALIASES[token] || []
}
