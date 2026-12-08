## 先准备数据库

需要一个 PostgreSQL（14 及以上）。本地最省事的方式：

```powershell
# 方式 A：已安装 PostgreSQL，创建库即
createdb -U postgres campus_club

# 方式 B：没有安装时，用免安装的 Windows 二进制包（EnterpriseDB 的 *-binaries.zip）
# 解压出 pgsql\ 后：
.\pgsql\bin\initdb.exe -D .\pgdata -U postgres -A trust -E UTF8 --locale=C
.\pgsql\bin\pg_ctl.exe -D .\pgdata -o "-p 5433" -l .\pgsql\pg.log start
.\pgsql\bin\createdb.exe -h 127.0.0.1 -p 5433 -U postgres campus_club
```

连接信息用环境变量配置，**不写死在代码里**：

| 变量 | 默认值 |
|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/campus_club` |
| `DB_USER` | `postgres` |
| `DB_PASSWORD` | `postgres` |

首次启动会自动建表（`users` / `activities` / `registrations` 及索引、序列）。
表为空时：如果 `data/` 下还有旧的 `users.csv` 等文件，会**一次性导入**；没有 CSV 才写入演示种子数据。

## 快速开始

```powershell
cd "Part 2\mini_project_DSH\campus-club-app"

$env:DB_URL = "jdbc:postgresql://127.0.0.1:5433/campus_club"
$env:DB_USER = "postgres"
$env:DB_PASSWORD = "postgres"

.\gradlew.bat run
```

看到 `Campus club app started: http://localhost:8080` 后打开 <http://localhost:8080>。

> 第一次运行要下载依赖（约 2–5 分钟），之后再启动是几秒钟。

配套的图文教程在上一级目录：`03-样板App实现步骤.html`。注意其中的「CSV 存储」一节描述的是升级前的实现，数据层现状以本 README 和 `Store.kt` 为准。

## 装到手机上

`../android-shell/` 是 WebView 套壳工程，`dist/campus-club-debug.apk` 是构建好的安装包。
手机和电脑连同一个 Wi-Fi，第一次启动填 `http://<电脑局域网 IP>:8080`，详见 `../04-Android套壳指南.html`。

## 自测

服务启动后，另开一个终端：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\smoke-test.ps1
```

它用真实 HTTP 请求跑 50 项检查（浏览、二维码、登录、报名、超员、审核、导出、注册等），
最后输出「50 通过，0 失败」。注意：它依赖数据库里存在种子活动 A001/A002，最好在干净的库上跑。

## 演示账号

| 用户名 | 密码 | 角色 | 能做什么 |
|---|---|---|---|
| `student1` | 123456 | 学生 | 浏览、报名、取消报名 |
| `organizer1` | 123456 | 组织者 | 发布活动、改截止/名额/地点、看名单、导出 CSV |
| `teacher1` | 123456 | 教师 | 审核活动（通过 / 驳回） |

也可以点登录页下方的「去注册」自建账号：学生或组织者二选一，注册成功后自动登录。
教师账号不开放自助注册（否则任何人都能自己批活动）。

### 创建管理员

先启动 PostgreSQL。若按上面的便携版步骤运行，在当前 PowerShell 中设置 `$env:DB_URL = 'jdbc:postgresql://127.0.0.1:5433/campus_club'`。系统安装版或远程数据库请使用对应的连接地址。

在同一个 PowerShell 窗口中，首次启动时设置管理员密码（至少 12 位）：

```powershell
$adminSecret = Read-Host '设置管理员密码（至少 12 位）' -AsSecureString
$env:APP_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new('', $adminSecret).Password
.\gradlew.bat run
```

默认账号为 `admin`。如这个账号名已被旧用户使用，先设置 `APP_ADMIN_USERNAME` 为一个未使用的账号名。首次创建后，后续启动可以省略密码变量，已有管理员密码会继续生效。登录后进入「管理」，可以查看总览、筛选及导出用户和活动、查看报名名单、调整普通账号身份、停用或恢复账号、取消活动和查看操作记录。

想恢复初始数据：停掉服务，执行
`psql -U postgres -d campus_club -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public;"`，
再启动（若 `data/` 里还有 CSV，会再次导入）。

## 功能一览

- 学生：注册、登录、搜索活动、活动详情、扫码报名（二维码）、我的报名、取消报名
- 组织者：新建活动（草稿）→ 提交审核 → 管理已发布活动（延期 / 扩容 / 改地点 / 取消）、报名名单、CSV 导出
- 教师：待审核列表、通过、驳回并写原因
- 状态机：`DRAFT → PENDING → PUBLISHED / REJECTED`，`PUBLISHED → CANCELLED / FINISHED`
- 业务校验：报名截止、名额上限、重复报名、开始后不可取消、上限不能小于已报名人数等
- 并发：报名用事务 + `SELECT ... FOR UPDATE` 锁活动行，避免最后一个名额被超卖

## 数据层

`src/main/kotlin/club/data/Store.kt` 是唯一直接访问数据库的地方：

- 查询：`user` / `activity` / `pendingActivities` / `confirmedRegistrations` …
- 修改：`register` / `cancelRegistration` / `createActivity` / `approve` / `reject` …
- 每个修改操作都在事务里；跨表判断（名额、状态机）先锁行再校验。

表结构：

| 表 | 主要字段 |
|---|---|
| `users` | `id`、`name`、`username`（唯一，忽略大小写）、`password`、`role`、`club` |
| `activities` | `id`、标题、社团、介绍、地点、要求、`capacity`、`deadline`、`start_at`、`end_at`、`organizer_id`、`status`、`review_note`、`created_at` |
| `registrations` | `id`、`activity_id`、`user_id`、`status`、`created_at`，`(activity_id, user_id)` 唯一 |

`data/` 目录现在只用于两件事：旧 CSV 的一次性导入、以及用户头像（`data/avatars/*.png`）。
**不要再改 CSV 来改数据**——数据库才是唯一事实来源。

## 目录结构

```
campus-club-app/
├─ build.gradle.kts           依赖（Ktor / PostgreSQL JDBC / HikariCP / ZXing）
├─ settings.gradle.kts
├─ gradlew.bat / gradlew
├─ data/                      旧 CSV（只用于首次导入）+ avatars/
└─ src/main/
   ├─ kotlin/club/
   │  ├─ Application.kt       启动入口、静态资源
   │  ├─ model/Model.kt       用户 / 活动 / 报名 / 状态枚举
   │  ├─ data/Csv.kt          旧 CSV 解析（仅迁移时用）
   │  ├─ data/Store.kt        PostgreSQL 仓储 + 业务规则
   │  └─ web/
   │     ├─ Session.kt        内存会话表
   │     ├─ Qr.kt             二维码 PNG
   │     ├─ Pages.kt          kotlinx.html 页面
   │     └─ Routes.kt         全部路由
   └─ resources/static/style.css
```

## 常见问题

**连不上数据库**：先确认 `DB_URL` 的端口和库名；便携版默认端口是 5433，系统安装版一般是 5432。

**密码认证失败**：`initdb -A trust` 只适合本地开发；改成密码认证后要同步设置 `DB_PASSWORD`。

**端口被占用**：`$env:APP_PORT=8081; .\gradlew.bat run`

**想让室友用手机扫码打开**：手机和电脑连同一个 Wi-Fi，二维码里用的是访问时的 Host，
用电脑的局域网地址（如 `http://192.168.1.5:8080`）打开一次页面，二维码就会指向这个地址。

## 这不是生产代码

密码明文、会话存在内存、没有 CSRF 防护、数据库账号有建表权限——这些都是教学简化。
上线前至少要做：密码哈希（bcrypt）、Ktor Sessions + 持久化、CSRF token、HTTPS、最小权限数据库账号。
