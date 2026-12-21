# PROJECT-CONTEXT — Vastbase 迁移工作台（vastbase-migrator）

> 本文档是所有 agent 的公共上下文。执行任何 feature 前必须先阅读本文档。

## 1. 项目背景

存量业务数据库 A（老库）向海量数据库（Vastbase G100，openGauss/PostgreSQL 系）B（新库）迁移。需要一个 **Web 可视化管理工具**，分两个阶段交付：

- **阶段一**：比对源库/目标库的表、存储过程、函数等对象，不一致则在目标库中补建，输出报告
- **阶段二**：数据迁移（vb_dump/vb_restore 编排）+ 迁移后一致性校验 + 报告

**关键约束：源库与目标库 均为海量数据库（同构迁移）**。管理工具部署在能同时网络访问源库、目标库 的机器上。

## 2. 技术栈（已确认，不得擅自更换）

| 项 | 选型 | 说明 |
|---|---|---|
| 语言/运行时 | Java 17 | — |
| 框架 | Spring Boot 3.x | 单 jar 部署 |
| 自身存储 | H2 文件模式 | 不依赖外部数据库，数据文件随 jar 部署目录 |
| 源库/目标库访问 | JDBC 直连 | PostgreSQL JDBC 驱动优先；备选 Vastbase 官方 JDBC（lib/ 目录动态加载） |
| 数据搬运 | vb_dump / vb_restore 外部命令 | **数据流绝不经过 JVM 内存** |
| 前端 | Vue3 + Element Plus | 前端构建集成进 Maven（frontend-maven-plugin），`mvn package` 自动构建并打进单 jar，不独立部署 |
| 构建 | Maven | — |

## 3. 架构铁律（违反即为错误实现）

1. **Java 不搬运数据**：1TB+ 数据量，所有数据迁移通过 ProcessBuilder 调用 `vb_dump`/`vb_restore` 完成，Java 只做编排、进度监控、状态记录。
2. **staging 写盘策略**：所有产物（补建 DDL 脚本、dump 文件、HTML 报告）先写入 staging 目录，全部操作成功后才移动到正式目录；失败不留半成品。目录结构：`{staging-root}/{task-type}/{taskId}/...`。
3. **报告一律 HTML**：所有面向人的报告（比对报告、迁移报告、校验报告）为 HTML 格式，禁止 Markdown 报告。spec/开发文档类除外。
4. **单实例单任务**：同一时刻只允许一个长任务（比对/补建/迁移/校验）运行，全局任务队列串行调度，避免资源争抢。
5. **编码 UTF-8 无 BOM**；命令执行需显式处理字符集（Windows 下子进程输出可能为 GBK，按平台判断解码）。

## 4. 目录结构约定

```
vastbase-migrator/
├── pom.xml
├── specs/                        # 本文档与 feature spec（不打进 jar）
├── frontend/                     # Vue3 前端源码（Vite 工程，构建产物由 Maven 打进 jar）
├── lib/                          # 可选：Vastbase JDBC 驱动 jar，启动时动态加载
├── data/                         # H2 数据文件（运行时生成，gitignore）
├── staging/                      # staging 根目录（运行时生成，gitignore）
├── reports/                      # HTML 报告正式目录（staging 成功后移入）
└── src/main/
    ├── java/com/vastbase/migrator/
    │   ├── MigrationToolApplication.java
    │   ├── config/               # Spring 配置、staging 路径、任务调度器
    │   ├── controller/           # REST API
    │   ├── service/
    │   │   ├── compare/          # 阶段一：对象比对
    │   │   ├── ddl/              # 阶段一：补建 DDL 生成与执行
    │   │   ├── migrate/          # 阶段二：vb_dump/vb_restore 编排
    │   │   ├── verify/           # 阶段二：一致性校验
    │   │   ├── report/           # HTML 报告生成
    │   │   ├── connection/       # 连接配置管理与连通性测试
    │   │   └── task/             # 任务框架：状态机、调度、日志
    │   ├── infra/
    │   │   ├── jdbc/             # 源库/目标库 动态数据源（JDBC 连接按需创建，用完关闭）
    │   │   ├── driver/           # JDBC 驱动加载：classpath 优先，lib/ 目录兜底
    │   │   ├── command/          # ProcessBuilder 封装：超时、日志采集、进程树 kill
    │   │   └── staging/          # staging 目录管理
    │   └── model/                # 实体与 DTO
    └── resources/
        ├── application.yml       # server.port、staging 路径、H2 路径、排除 schema 清单
        ├── schema.sql            # H2 建表（Spring Boot 自动执行）
        └── static/               # Vue3 构建产物
```

## 5. 通用约定

- **API 风格**：REST，前缀 `/api`，JSON。统一响应包 `{code, message, data}`，业务错误用 `code` 区分，HTTP 状态码只用于传输层错误。
- **无登录鉴权**：内网工具，不做用户体系（已确认的简化决策）。
- **任务模型**：所有长任务共用一张 `task` 状态机表 + `task_log` 日志表，状态：`PENDING → RUNNING → COMPLETED / FAILED / CANCELLED`。前端轮询任务状态（不引入 WebSocket，保持简单）。
- **密码存储**：数据库密码 AES-256-GCM 加密后存 H2，密钥来自部署目录下的本地密钥文件（首次启动自动生成）。
- **测试**：JUint 5 + Spring Boot Test。比对引擎、DDL 生成排序、状态机等纯逻辑必须有单元测试；JDBC 相关用 H2 兼容模式或嵌入式验证结构逻辑，真实 源库/目标库 联通测试由人工在联调阶段执行。
- **报告生成**：使用字符串模板拼接 HTML（不引入模板引擎，遵循极简依赖原则）。

## 6. 环境信息

- 开发机：Windows（PowerShell 7+）
- 部署机：Linux（预期），需 JRE 17；vb_dump/vb_restore 由运维安装（spec 中命令模板做成可配置以适配路径差异）
- 目标库：Vastbase G100 V2.2 (Build 15) Release（patch 8，openGauss 内核 5.0.0，x86_64 Linux；兼容模式 `dbcompatibility` 需在连接测试时校验 源库/目标库 一致）
- **工具数据库用户要求**（Vastbase 实测约束）：openGauss/Vastbase 禁止初始用户（vastbase）远程登录，工具必须使用业务用户；该用户需具备业务 schema 下对象的 SELECT 权限（含序列——读取 last_value 经 pg_sequence_parameters，需要序列对象权限）

## 7. Feature 清单与执行顺序

| 顺序 | Spec 文件 | 阶段 |
|---|---|---|
| 1 | [对象比对与补建.md](./features/对象比对与补建.md) + [对象比对与补建_技术方案.md](./features/对象比对与补建_技术方案.md) | 阶段一 |
| 2 | [数据迁移与校验.md](./features/数据迁移与校验.md) + [数据迁移与校验_技术方案.md](./features/数据迁移与校验_技术方案.md) | 阶段二（依赖阶段一的连接管理、任务框架、staging、报告基础设施） |

阶段二开工前，阶段一必须已验收通过（比对→补建→复检清零闭环可用）。

## 8. 变更记录

| 日期 | 变更内容 | 原因 |
|---|---|---|
| 2026-12-17 | 前端构建集成进 Maven 构建（frontend-maven-plugin）：`mvn package` 自动 npm install + vite build，产物输出到 `resources/static/` 打进单 jar，不独立部署前端 | 用户确认不采用前后端分离模式，方便使用与部署 |
| 2026-12-17 | Vastbase G100 真实库端到端联调兼容适配：①兼容模式参数改查 pg_settings（dbcompatibility/sql_compatibility 双参数名，Vastbase 为 sql_compatibility=A）；②序列维度改用 pg_class(relkind='S')+pg_sequence_parameters（Vastbase 无 pg_sequences 视图）；③TYPE/PRIVILEGE 维度排除关系影子对象（pg_type 行类型/序列 ACL）消除误报；④标准 PG JDBC 连 Vastbase 在认证协商阶段被服务端 EOF 断连 → DriverLoader 兜底特征扩展（EOF/connection attempt failed/forbid remote）+ URL 前缀转换 jdbc:opengauss，lib/ 放 openGauss 官方驱动（opengauss-jdbc-5.0.0-og.jar）；⑤全部源/目标库连接统一经 DynamicDataSource 走兜底链路 | 真实测试库（docker 双实例 25432/25433）联调发现，用户要求注意兼容（生产为直连环境） |
| 2026-12-17 | 目标库背景由 Vastbase G100（海量）修正为瀚高 HighgoDB；工具名 vb_dump/vb_restore → sys_dump/sys_restore | 用户确认实际目标库为瀚高 HighgoDB（已回退，见下条） |
| 2026-12-17 | 回退至 Vastbase G100：工具名恢复 vb_dump/vb_restore、驱动兜底恢复 Vastbase 官方 JDBC、兼容模式恢复 `dbcompatibility`，并记录实测版本 V2.2 (Build 15) Release / openGauss 5.0.0 | 用户重新确认数据库为 Vastbase G100 V2.2（本次瀚高修改全部回退，风险修复不受影响） |
| 2026-12-17 | 全局术语统一：A/B（源库 A、目标库 B）改称「源库/目标库」，字段名 a_rows/b_rows/a_size_bytes/checksum_a/checksum_b → source_rows/target_rows/source_size_bytes/checksum_source/checksum_target，枚举 MISSING_IN_B/EXTRA_IN_B → MISSING_IN_TARGET/EXTRA_IN_TARGET | 用户要求统一命名 |
