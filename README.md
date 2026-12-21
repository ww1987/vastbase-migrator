# vastbase-migrator

> Vastbase G100 同构数据库迁移工作台 —— 支持 **Web** 与 **终端 TUI** 双形态，覆盖对象比对、DDL 补建、数据迁移与一致性校验全流程。

[![Java](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.5-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Vue](https://img.shields.io/badge/Vue-3-4FC08D?logo=vue.js&logoColor=white)](https://vuejs.org/)
[![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)](https://docs.docker.com/compose/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

## 项目简介

`vastbase-migrator` 用于 **Vastbase G100 到 Vastbase G100 的同构数据库迁移**。工具部署在能同时访问源库与目标库的机器上，通过 JDBC 完成结构比对与校验，通过 `vb_dump` / `vb_restore` 完成数据搬运（数据流不经过 JVM 内存），适用于大容量数据库迁移场景。

- **Web 模式**：内嵌 Vue 3 + Element Plus 管理界面，单 jar 启动，浏览器访问。
- **TUI 模式**：同一 jar 通过 `--tui` 启动，基于 JLine3 的终端界面，适合无图形环境的运维机/跳板机使用。
- **自身存储**：内嵌 H2 文件数据库，无需额外部署数据库；连接密码使用 AES-256-GCM 加密保存。
- **全局任务调度**：同构迁移的全部长任务共用任务状态机与日志表，串行执行，避免资源争抢。

## 功能特性

| 模块 | Web | TUI | 说明 |
|---|:---:|:---:|---|
| 连接管理 | ✓ | ✓ | 源库/目标库连接维护、连通性测试、兼容模式校验、密码加密存储 |
| 工具检查 | ✓ | ✓ | 检查 `vb_dump` / `vb_restore` 可用性与来源（`GAUSSHOME`、显式路径、内置目录、`PATH`） |
| 对象比对 | ✓ | ✓ | 表、约束、索引、序列、视图、函数、触发器、类型、权限、注释 10 个维度；差异筛选分页与源/目标定义对比 |
| 复检闭环 | ✓ | ✓ | 对已完成比对任务再次比对，验证差异是否清零 |
| DDL 补建 | ✓ | ✓ | 按依赖分批生成补建脚本；条目预览/编辑/重试、人工处理项标记、执行补建、脚本导出与快照查看 |
| 数据迁移 | ✓ | ✓ | 创建任务并预检；源库表列表搜索勾选；并行度、覆盖模式；实时进度与 dump/restore 日志；任务/单表重试 |
| 一致性校验 | ✓ | ✓ | 行数对比、checksum 抽样/分片校验；结果筛选分页；校验报告导出 |
| 报告中心 | ✓ | ✓ | 比对、迁移、校验 HTML 报告的保存、浏览与下载 |
| 首页仪表盘 | ✓ | ✓ | 连接、任务、差异维度分布、一致率与迁移产物概览 |

## 界面预览

**TUI 主菜单**

```text
 ───────────────────────────────────────────────────────────────────────────
  Vastbase 迁移工作台 TUI  › 主菜单
 ───────────────────────────────────────────────────────────────────────────

    Vastbase 迁移工作台 — 终端界面
    源库 / 目标库对象比对、DDL 补建、数据迁移与一致性校验

    ▸ 首页仪表盘    连接、任务、比对差异、校验一致率与迁移产物概览
      连接管理      源库/目标库连接维护、连通性测试与服务端工具验证
      比对任务      发起对象比对、差异明细筛选、定义对比与复检闭环
      DDL 补建      生成/执行补建脚本、条目编辑与重试、快照与脚本导出
      数据迁移      创建迁移任务（预检/表选择）、进度日志与单表重导
      一致性校验    校验任务列表、结果筛选分页与校验报告导出
      报告中心      比对/迁移校验 HTML 报告浏览与导出
      退出          退出终端界面
```

Web 模式启动后访问 `http://localhost:8080`，左侧导航与 TUI 主菜单模块一一对应。

## 技术栈

| 层次 | 选型 |
|---|---|
| 语言 / 运行时 | Java 17 |
| 后端框架 | Spring Boot 3.4.5、Spring JDBC |
| 自身存储 | H2 文件模式（PostgreSQL 兼容模式） |
| 数据库访问 | PostgreSQL JDBC 驱动；内置 `lib/opengauss-jdbc-5.0.0-og.jar` 兜底加载 |
| 迁移执行 | 外部命令 `vb_dump` / `vb_restore`（`ProcessBuilder` 编排） |
| 前端 | Vue 3、Vue Router、Element Plus、Axios、Vite |
| 终端界面 | JLine3 3.27.1（raw mode / 备用屏幕 / 自绘表格与表单） |
| 构建与部署 | Maven（集成 `frontend-maven-plugin`，前后端打为单个可执行 jar）、Docker / Docker Compose |

## 工作流程

```mermaid
flowchart LR
    A[连接管理<br/>源库 / 目标库] --> B[工具检查<br/>vb_dump / vb_restore]
    B --> C[对象比对<br/>10 个维度]
    C --> D[DDL 补建<br/>生成 / 执行脚本]
    D --> E[复检<br/>确认差异清零]
    E --> F[数据迁移<br/>dump / restore]
    F --> G[一致性校验<br/>行数 / checksum]
    C --> H[HTML 报告]
    F --> H
    G --> H
```

**阶段一：对象比对与补建**

1. 配置源库/目标库连接，测试连通性并检查两端兼容模式一致。
2. 发起对象比对，查看差异明细与源/目标定义差异。
3. 对差异生成 DDL 补建脚本，按批次执行或导出人工处理。
4. 执行复检，确认差异清零。

**阶段二：数据迁移与校验**

1. 新建数据迁移任务，填写 schema、并行度、覆盖模式，可搜索并勾选迁移表。
2. 启动任务后由 `vb_dump` 导出、清空目标表、`vb_restore` 导入；界面实时展示表级进度与日志。
3. 发起一致性校验（行数、checksum 抽样/分片），查看结果并导出报告。
4. 在报告中心统一浏览、下载 HTML 报告。

## 快速开始

### 环境要求

- JDK 17+
- Maven 3.8+
- 首次完整构建时，`frontend-maven-plugin` 会自动下载 Node.js v20.18.1 并执行 `npm install`，需要联网
- 可访问的 Vastbase G100 源库与目标库，以及可执行的 `vb_dump` / `vb_restore`

### 本地构建与启动

```bash
# 构建前端并打包为单个可执行 jar
mvn clean package

# Web 模式：默认监听 127.0.0.1:8080
java -jar target/vastbase-migrator-0.1.0-SNAPSHOT.jar

# TUI 模式：需要交互式终端，窗口建议不小于 100x28
java -jar target/vastbase-migrator-0.1.0-SNAPSHOT.jar --tui
```

> Web 与 TUI 共用 `./data` 下的 H2 文件数据库，H2 为单进程锁，**同一数据目录不能同时运行两个实例**。

### 前端开发模式

```bash
# 终端 1：启动后端（8080）
java -jar target/vastbase-migrator-0.1.0-SNAPSHOT.jar

# 终端 2：启动 Vite 开发服务器（5173，/api 代理到 8080）
cd frontend
npm install
npm run dev
```

## Docker 部署

```bash
# 首次或代码变更后：先构建 jar，再构建镜像并启动
mvn clean package
docker compose up -d --build
```

- Web 访问地址：`http://<主机>:8080`
- 镜像/容器/Compose 服务名：`vastbase-migrator`
- 健康检查：容器内探测 `127.0.0.1:8080`
- 默认环境变量：`SERVER_ADDRESS=0.0.0.0`、`TZ=Asia/Shanghai`、`JAVA_OPTS=-Xms512m -Xmx2g`

### 在 Docker 中运行 TUI

由于 H2 单进程锁，需先停止 Web 容器，再复用同一数据卷进入 TUI：

```bash
docker compose stop vastbase-migrator
docker compose run --rm vastbase-migrator --tui
# 使用完成后恢复 Web 服务
docker compose start vastbase-migrator
```

### 挂载 Vastbase 客户端工具

容器镜像默认不包含 `vb_dump` / `vb_restore`，可通过以下任一方式提供：

1. 在 `docker-compose.yml` 中取消注释并挂载数据库安装目录，同时设置 `GAUSSHOME`：

   ```yaml
   environment:
     GAUSSHOME: /opt/gausshome
   volumes:
     - /path/to/vastbase:/opt/gausshome:ro
   ```

2. 将工具放入 `tools/linux-x64/` 后重新 `docker compose up -d --build`。
3. 通过 `VB_DUMP_PATH` / `VB_RESTORE_PATH` 显式指定可执行文件路径。

### 数据持久化

| 数据卷 | 容器路径 | 内容 |
|---|---|---|
| `vastbase-migrator-data` | `/app/data` | H2 数据库文件与 `.secret.key` |
| `vastbase-migrator-staging` | `/app/staging` | 补建脚本、dump 产物、报告临时区 |
| `vastbase-migrator-reports` | `/app/reports` | 正式 HTML 报告 |

> `.secret.key` 用于加解密数据库连接密码，请与 `data` 目录一并备份；密钥丢失后已保存的连接密码无法解密。

## 配置说明

主要配置项位于 `src/main/resources/application.yml`，可通过环境变量或启动参数覆盖：

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `server.port` | `8080` | Web 服务端口 |
| `server.address` | `127.0.0.1` | 监听地址；需远程访问时设置 `SERVER_ADDRESS=0.0.0.0` |
| `spring.datasource.url` | `jdbc:h2:file:./data/vastbase-migrator;MODE=PostgreSQL` | 工具自身 H2 数据文件 |
| `app.staging-root` | `./staging` | 任务产物暂存目录 |
| `app.reports-root` | `./reports` | HTML 报告目录 |
| `app.tools-root` | `./tools` | 随部署包提供的客户端工具目录 |
| `app.gausshome` | `${GAUSSHOME:}` | Vastbase 服务端安装目录（优先从 `$GAUSSHOME/bin` 解析工具） |
| `app.vb-dump-path` | `${VB_DUMP_PATH:}` | 显式指定 `vb_dump` 路径（优先级最高） |
| `app.vb-restore-path` | `${VB_RESTORE_PATH:}` | 显式指定 `vb_restore` 路径（优先级最高） |
| `app.excluded-schemas` | `[]` | 比对/校验时排除的 schema |
| `migrate.dump-template` / `restore-template` | 见配置文件 | `vb_dump` / `vb_restore` 命令模板（已按 Vastbase G100 语法校准） |
| `migrate.verify-parallelism` 等 | 见配置文件 | 校验并行度、默认分片数、抽样比例、Top-N 等 |

**安全提示**：工具不内置登录认证，默认仅监听本机；Docker 部署直接暴露端口时请自行通过防火墙或反向代理限制访问来源。

## TUI 快捷键

TUI 底部会按当前页面展示可用按键提示，常用按键如下：

| 按键 | 作用 |
|---|---|
| `↑` / `↓`、`PgUp` / `PgDn` | 选择行 / 滚动内容 |
| `Enter` | 进入页面、确认或编辑字段 |
| `Esc` | 返回上一级或退出（有运行中任务时会二次确认） |
| `Ctrl+S` | 提交表单 |
| `/` | 搜索（连接、表名、差异等列表） |
| `N` / `E` / `D` | 新建 / 编辑 / 删除（按页面支持情况） |
| `F` | 状态或类型筛选 |
| `R` | 刷新列表 |
| `K` / `V` / `O` | 复检 / 发起校验 / 查看校验结果（按页面支持情况） |
| `L` / `空格` | 加载源库表 / 勾选迁移表（新建迁移任务） |
| `X` / `D` | 导出脚本或报告（按页面支持情况） |

## 项目结构

```text
vastbase-migrator/
├── pom.xml                         # Maven 构建（集成前端构建）
├── Dockerfile
├── docker-compose.yml
├── lib/                            # openGauss JDBC 驱动兜底 jar
├── tools/                          # 可选的随包分发的 vb_dump / vb_restore
├── specs/                          # 产品与特性设计文档
├── frontend/                       # Vue 3 前端源码（Vite）
│   ├── src/views/                  # 连接、比对、DDL、迁移、校验、报告页面
│   └── vite.config.js              # 构建产物输出到后端 resources/static
└── src/
    ├── main/java/com/vastbase/migrator/
    │   ├── MigrationToolApplication.java
    │   ├── common/                 # 统一响应、异常与错误码
    │   ├── config/                 # 配置、任务调度与基础设施装配
    │   ├── controller/             # 健康检查与任务接口
    │   ├── connection/             # 连接管理
    │   ├── compare/                # 对象比对与复检
    │   ├── ddl/                    # DDL 补建生成与执行
    │   ├── migrate/                # vb_dump / vb_restore 编排
    │   ├── verify/                 # 一致性校验
    │   ├── report/                 # HTML 报告生成与存储
    │   ├── task/                   # 全局任务状态机与日志
    │   ├── infra/                  # JDBC 驱动、命令执行、staging、加密
    │   ├── model/                  # 实体与 DTO
    │   └── tui/                    # 终端界面（JLine3）
    ├── main/resources/
    │   ├── application.yml
    │   ├── schema.sql              # H2 建表脚本（启动时自动执行）
    │   └── static/                 # 前端构建产物（打包生成，不入库）
    └── test/java/com/vastbase/migrator/  # JUnit 5 单元测试与上下文测试
```

## API 概览

所有接口前缀为 `/api`，统一返回 `{code, message, data}`：

| 模块 | 接口 |
|---|---|
| 健康检查 | `GET /api/ping` |
| 连接管理 | `GET/POST /api/connections`、`PUT/DELETE /api/connections/{id}`、`POST /api/connections/test`、`POST /api/connections/{id}/test` |
| 工具检查 | `GET /api/tools/check` |
| 对象比对 | `GET/POST /api/compare-tasks`、`GET /api/compare-tasks/{id}/diffs`、`POST /api/compare-tasks/{id}/recheck`、`GET /api/compare-tasks/{id}/recheck-view` |
| DDL 补建 | `GET /api/compare-tasks/{compareTaskId}/ddl`、`POST .../ddl/generate`、`POST .../ddl/execute`、`GET .../ddl/file`、`GET .../ddl/snapshots`、`PUT .../ddl/{ddlId}`、`POST .../ddl/{ddlId}/retry` |
| 数据迁移 | `GET/POST /api/migrate-tasks`、`GET /api/migrate-tasks/source-tables`、`GET /api/migrate-tasks/{id}/progress`、`GET /api/migrate-tasks/{id}/logs`、`POST .../{id}/start`、`POST .../{id}/retry`、`POST .../{id}/retry-table` |
| 一致性校验 | `GET/POST /api/verify-tasks`、`GET /api/verify-tasks/{id}/result` |
| 报告中心 | `GET /api/reports`、`GET /api/reports/{id}/download` |
| 任务控制 | `GET /api/tasks/{id}/status`、`GET /api/tasks/{id}/logs`、`POST /api/tasks/{id}/cancel` |

## 测试

```bash
# 运行全部测试（会先执行前端构建）
mvn test

# 前端已构建时跳过 Node/npm 步骤，仅跑后端测试
mvn test -Dskip.installnodenpm=true -Dskip.npm=true
```

测试使用 H2 内存数据库，覆盖比对引擎、DDL 生成与排序、任务状态机、迁移校验、报告生成、TUI 基础组件与无头渲染等。

## 常见问题

**Q：启动时报 H2 数据库被占用？**
同一 `data` 目录只允许一个进程访问。请确认没有同时启动 Web 与 TUI，或同一数据卷没有运行多个容器实例。

**Q：连接 Vastbase 失败或鉴权阶段断开？**
请使用具备业务 schema 读取权限的普通业务用户（Vastbase / openGauss 禁止初始用户远程登录）；工具会优先使用 PostgreSQL JDBC 驱动，遇到认证阶段 EOF 或远程登录限制时自动切换 `lib/opengauss-jdbc-5.0.0-og.jar`。同时请确认源库与目标库兼容模式（`dbcompatibility` / `sql_compatibility`）一致。

**Q：任务提示找不到 `vb_dump` / `vb_restore`？**
按优先级排查：`VB_DUMP_PATH` / `VB_RESTORE_PATH` → `GAUSSHOME` 环境变量 → `tools/<平台>` 随包目录 → 系统 `PATH`。Docker 部署请参考[挂载 Vastbase 客户端工具](#挂载-vastbase-客户端工具)。

**Q：迁移校验或比对出现人工处理项？**
部分 DDL 无法自动生成或依赖人工确认，界面会标记为人工处理并放入独立批次，请按脚本提示手工处理后使用复检/校验确认。

**Q：从旧版本 `db-migration-tool` 改名后如何保留历史数据？**
- 本地运行：将 `data/migration.mv.db` 重命名为 `data/vastbase-migrator.mv.db`（`.secret.key`、`staging/`、`reports/` 保持原位）。
- Docker：旧卷 `migration-data` / `migration-staging` / `migration-reports` 对应新卷 `vastbase-migrator-data` / `vastbase-migrator-staging` / `vastbase-migrator-reports`，可迁移卷数据或将旧卷挂载到相同容器路径。

## 许可证

本项目采用 [Apache License 2.0](LICENSE) 开源，Copyright 2026 vastbase-migrator contributors。

### 第三方组件与许可

本项目依赖及随仓库分发（`lib/`）的第三方组件遵循其各自许可证，与本项目许可证相互独立：

| 组件 | 许可 | 说明 |
|---|---|---|
| Spring Boot / Spring Framework | Apache-2.0 | 后端框架（Maven 依赖） |
| H2 Database Engine | MPL 2.0 / EPL 1.0 双许可 | 工具自身存储（Maven 依赖） |
| PostgreSQL JDBC Driver | BSD-2-Clause | 源库/目标库 JDBC 访问 |
| openGauss JDBC Driver（`lib/opengauss-jdbc-5.0.0-og.jar`） | PostgreSQL License（BSD 风格） | 驱动兜底加载，jar 内保留原始 LICENSE |
| JLine 3 | BSD-3-Clause | TUI 终端界面 |
| Vue 3 / Vue Router / Element Plus / Axios / Vite | MIT | 前端界面与构建 |
| Vastbase G100 及 `vb_dump` / `vb_restore` | 海量数据商业许可 | 不随本仓库分发，由使用方自行安装并取得授权 |

以上第三方许可均为宽松许可，与本项目采用的 Apache-2.0 兼容，各组件仍受其原始许可约束。本项目 Apache-2.0 许可**不授予**任何第三方软件（包括 Vastbase 数据库及客户端工具）的使用授权；商业使用或再分发前，请自行确认已取得 Vastbase 等第三方软件的合法授权，并遵守各组件许可条款。
