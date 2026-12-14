# EAM 企业架构资产管理平台

EAM 用于统一管理业务与 IT 架构资产，支撑建模、变更评审、影响仿真、基线发布和持续治理。功能范围见产品设计 V0.3 与技术设计 V0.2，分别在 `docs/需求/` 下。

用户说明书见 `docs/用户手册/`：`用户说明书.md` 为源稿，另有 Word、PDF 与自包含 HTML 版本，包含系统定位、总体架构图、主流程、模块说明、分角色操作指南与标准对照。

## 代码结构

| 路径 | 说明 |
|---|---|
| `website/frontend` | Vue 3、TypeScript、Vite、Element Plus。九模块页面、拓扑画布和通用台账/表单组件 |
| `website/backend` | Spring Boot 3.5、Java 21。会话鉴权、资产与关系、草稿、评审、基线发布、仿真、报表、附件、项目及专项治理 |
| `deploy` | Docker Compose、后端/前端镜像、Nginx 反向代理、宝塔站点代理、备份、接口与浏览器验收脚本 |

## 快速开始

环境要求和完整命令见 [本地安装与宝塔部署](本地安装与宝塔部署.md)。本地最短路径：

```bash
python deploy/init-local-env.py
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build --wait
```

访问 `http://127.0.0.1:18080/`，演示账号由本地 `deploy/.env` 提供。

## 测试

```bash
mvn -B -f website/backend/pom.xml test
npm --prefix website/frontend run build
node --env-file=deploy/.env deploy/smoke-test.mjs
```

浏览器验收使用 `deploy/browser-smoke.cjs`，需先安装 Playwright 并启用本地演示模式。
## 演示数据

`deploy/seed-demo.mjs` 通过正式 API 生成演示数据，保持资产版本、评审与基线一致：

```bash
EAM_BASE=http://eam.ycoda.cn/api/v1 EAM_ADMIN_PASSWORD=... EAM_SEED_PASSWORD=... EAM_SEED_PREFIX=demo node deploy/seed-demo.mjs
```

脚本会创建 `demo.designer` / `demo.reviewer` 服务账号，并生成 29 项跨域资产、30 条发布基线、项目与门禁、风险与整改、合规巡检、仿真案例及各专项治理记录。重复执行会跳过已存在的数据；标记了同步的产品与市场资产会走变更评审补齐层级属性。
