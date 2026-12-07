技术契约草案
本文作为 Android App、Ktor 后端、数据库和部署工作的共同约定。所有模块以本文中的字段、状态和 API 名称为准。团队确认“待确认决策”后，应更新本文，再开始并行实现。

1. 模块目录与负责人
   使用单一 GitHub 仓库，Android 客户端与后端分开。客户端只能通过后端 API 访问数据。
   project/
   ├── android-app/ # 成员 A：App 基础、登录与导航
   │ └── app/
   ├── backend/ # 成员 D：Ktor、数据库、审核 API
   │ └── src/
   ├── deploy/ # 成员 D：Docker 与 Compose
   ├── docs/ # 全组维护
   │ ├── api-contract.md
   │ ├── database-design.md
   │ └── decisions.md
   ├── .env.example
   └── README.md
   模块 负责人 职责
   App 基础与登录 成员 A Jetpack Compose 框架、导航、模拟登录、统一网络客户端
   学生端 成员 B 活动列表、搜索、详情、报名、已报名列表、本地提醒
   组织者端 成员 C 创建、修改、取消活动；查看报名和审核状态
   后端、数据库、审核与部署 成员 D Ktor、PostgreSQL、Flyway、角色校验、审核流程、Compose 部署
   API 与数据契约 全组 评审并共同维护本文及相关设计文档
2. 通用约定

- API 根路径：`/api/v1`。
- 请求与响应：JSON，字段使用 camelCase。
- 数据库表名和列名：`snake_case`。
- ID：UUID 字符串。
- 时间：API 使用带时区的 ISO-8601 时间戳；数据库统一存储为 UTC。
- 金额：本项目不涉及。
- 未实现的功能不得返回伪造的成功结果。
- 所有需登录的 API 都要求 Authorization: Bearer <token></token>。
- 学校统一身份认证暂不接入，演示账号仅用于课程演示。
- 服务端必须执行权限和业务规则校验；客户端隐藏按钮不构成权限控制。
- API 不返回密码或密码哈希。
- 所有错误使用统一 JSON 格式：
  {
  "error": {
  "code": "ACTIVITY_FULL",
  "message": "This activity has reached capacity."
  }
  }
  主要 HTTP 状态码：
  状态码 用途
  200 请求成功
  201 资源已创建
  400 请求字段或格式无效
  401 未登录或 token 无效
  403 已登录，但角色或资源权限不足
  404 资源不存在，或当前用户无权查看该资源
  409 状态冲突，例如重复报名、名额已满
  500 未预期的服务端错误，不得在响应中泄露内部信息

3. 数据库表草案
   数据库使用 PostgreSQL；Flyway 管理迁移。所有表包含 created_at，需要追踪更新时间的表另外包含 updated_at。时间列存 UTC。
   users
   字段 类型 说明
   id UUID，主键 用户 ID
   login_name VARCHAR，唯一 演示登录名
   display_name VARCHAR 姓名或显示名称
   password_hash VARCHAR 密码哈希，不存明文密码
   role VARCHAR STUDENT、`ORGANIZER` 或 TEACHER
   created_at TIMESTAMPTZ 创建时间

clubs
字段 类型 说明
id UUID，主键 社团 ID
name VARCHAR 社团名称
description TEXT 社团简介
created_at TIMESTAMPTZ 创建时间

club_memberships
用于确定组织者属于哪些社团，以及其是否有权管理该社团活动。
字段 类型 说明
club_id UUID，外键 → clubs.id 社团
user_id UUID，外键 → users.id 用户
membership_role VARCHAR 社团内角色，例如 ORGANIZER
created_at TIMESTAMPTZ 创建时间

主键为 (club_id, user_id)。
activities
字段 类型 说明
id UUID，主键 活动 ID
club_id UUID，外键 → clubs.id 所属社团
organizer_id UUID，外键 → users.id 创建者
title VARCHAR 活动标题
description TEXT 活动介绍
location VARCHAR 活动地点
requirements TEXT 参与要求
capacity INTEGER 最大报名人数，必须大于 0
registration_deadline TIMESTAMPTZ 报名截止时间
status VARCHAR 活动状态枚举
created_at TIMESTAMPTZ 创建时间
updated_at TIMESTAMPTZ 修改时间

本契约未定义单独的活动开始时间字段，因为原始要求中未明确该字段。提醒功能如何确定提醒时间，列在待确认决策中。
registrations
字段 类型 说明
id UUID，主键 报名记录 ID
activity_id UUID，外键 → activities.id 活动 ID
student_id UUID，外键 → users.id 学生 ID
status VARCHAR 报名状态枚举
registered_at TIMESTAMPTZ 报名时间
created_at TIMESTAMPTZ 记录创建时间
updated_at TIMESTAMPTZ 修改时间

对 (activity_id, student_id) 建唯一约束，确保同一学生不能重复报名同一活动。
reviews
字段 类型 说明
id UUID，主键 审核记录 ID
activity_id UUID，外键 → activities.id 被审核活动
teacher_id UUID，外键 → users.id 审核教师
decision VARCHAR APPROVED 或 REJECTED
comment TEXT，可空 审核意见；驳回时必须填写
reviewed_at TIMESTAMPTZ 审核时间

4. 枚举
   用户角色 UserRole

- STUDENT
- ORGANIZER
- TEACHER
  活动状态 ActivityStatus
- PENDING：等待审核，学生不可见。
- APPROVED：审核通过，可被学生浏览和报名。
- REJECTED：审核驳回，学生不可见。
- CANCELLED：活动取消，学生不可报名。
  报名状态 RegistrationStatus
- REGISTERED：已报名。
- CANCELLED：报名已取消。
  审核决定 ReviewDecision
- APPROVED
- REJECTED

5. REST API 契约
   所有 API 均使用 /api/v1 前缀。以下响应为成功响应示例；错误使用统一错误格式。
   登录
   POST /api/v1/auth/login

请求：
{
"loginName": "student01",
"password": "demo-password"
}
成功：`200`
{
"token": "demo-token",
"user": {
"id": "uuid",
"displayName": "Student One",
"role": "STUDENT"
}
}
主要错误：`400 INVALID_REQUEST`、`401 INVALID_CREDENTIALS`。
浏览和搜索活动
GET /api/v1/activities?query=guitar&page=1&pageSize=20

仅返回 APPROVED 活动。`query` 可选，搜索标题、介绍和社团名称。

成功：`200`
{
"items": [
{
"id": "uuid",
"clubId": "uuid",
"clubName": "Guitar Club",
"title": "Open Day",
"description": "Activity introduction",
"location": "Room 101",
"requirements": "Open to students",
"capacity": 40,
"registeredCount": 12,
"registrationDeadline": "2026-12-20T10:00:00Z",
"status": "APPROVED"
}
],
"page": 1,
"pageSize": 20,
"totalItems": 1,
"totalPages": 1
}
主要错误：`400 INVALID_PAGINATION`。
查看活动详情
GET /api/v1/activities/{activityId}

成功：`200`，返回活动详情及 registeredCount。

主要错误：`404 ACTIVITY_NOT_FOUND`。学生仅能读取 APPROVED 活动；组织者和教师按权限读取。
创建活动并提交审核
POST /api/v1/activities

仅 ORGANIZER 可调用。创建后状态固定为 PENDING。

请求：
{
"clubId": "uuid",
"title": "Open Day",
"description": "Activity introduction",
"location": "Room 101",
"requirements": "Open to students",
"capacity": 40,
"registrationDeadline": "2026-12-20T10:00:00Z"
}
成功：`201`
{
"id": "uuid",
"status": "PENDING"
}
主要错误：`400 INVALID_REQUEST`、`403 CLUB_ACCESS_DENIED`。
修改活动
PUT /api/v1/activities/{activityId}

仅有权管理该活动社团的组织者可调用。成功响应为更新后的活动对象。

可修改字段：
{
"title": "Open Day",
"description": "Updated introduction",
"location": "Room 202",
"requirements": "Open to students",
"capacity": 50,
"registrationDeadline": "2026-12-21T10:00:00Z"
}
主要错误：`400 INVALID_REQUEST`、`403 ACTIVITY_ACCESS_DENIED`、`404 ACTIVITY_NOT_FOUND`、`409 INVALID_ACTIVITY_STATE`。

活动修改是否触发重新审核，需团队确认。
取消活动
POST /api/v1/activities/{activityId}/cancel

仅活动所属社团的授权组织者可调用。成功：`200`
{
"id": "uuid",
"status": "CANCELLED"
}
主要错误：`403 ACTIVITY_ACCESS_DENIED`、`404 ACTIVITY_NOT_FOUND`、`409 INVALID_ACTIVITY_STATE`。
报名活动
POST /api/v1/activities/{activityId}/registrations

仅 STUDENT 可调用。活动 ID 可由二维码承载，但报名仍由此 API 完成。

请求体为空。

成功：`201`
{
"id": "uuid",
"activityId": "uuid",
"status": "REGISTERED",
"registeredAt": "2026-12-07T10:00:00Z"
}
主要错误：

- 401 UNAUTHORIZED
- 403 ROLE_FORBIDDEN
- 404 ACTIVITY_NOT_FOUND
- 409 ACTIVITY_NOT_OPEN：活动未审核通过或已取消
- 409 REGISTRATION_CLOSED：已过截止时间
- 409 ACTIVITY_FULL：名额已满
- 409 ALREADY_REGISTERED：已存在有效报名
  查看当前学生已报名活动
  GET /api/v1/me/registrations?page=1&pageSize=20

仅 STUDENT 可调用。成功响应为标准分页结构，`items` 中包含报名状态和活动摘要。默认只返回 REGISTERED，是否包含已取消报名需团队确认。

主要错误：`400 INVALID_PAGINATION`、`403 ROLE_FORBIDDEN`。
查看活动报名名单
GET /api/v1/activities/{activityId}/registrations?page=1&pageSize=20

仅活动所属社团的授权组织者或教师可调用。

成功：`200`
{
"items": [
{
"studentId": "uuid",
"displayName": "Student One",
"status": "REGISTERED",
"registeredAt": "2026-12-07T10:00:00Z"
}
],
"page": 1,
"pageSize": 20,
"totalItems": 1,
"totalPages": 1
}
主要错误：`403 ACTIVITY_ACCESS_DENIED`、`404 ACTIVITY_NOT_FOUND`。
查看待审核活动
GET /api/v1/reviews/pending?page=1&pageSize=20

仅 TEACHER 可调用。成功：`200`，返回标准分页结构。

主要错误：`401 UNAUTHORIZED`、`403 ROLE_FORBIDDEN`、`400 INVALID_PAGINATION`。
审核活动
POST /api/v1/reviews/{activityId}

仅 TEACHER 可调用。

通过请求：
{
"decision": "APPROVED",
"comment": null
}
驳回请求：
{
"decision": "REJECTED",
"comment": "Please clarify the activity requirements."
}
成功：`200`
{
"activityId": "uuid",
"status": "APPROVED",
"reviewedAt": "2026-12-07T10:00:00Z"
}
主要错误：`400 INVALID_REVIEW`、`403 ROLE_FORBIDDEN`、`404 ACTIVITY_NOT_FOUND`、`409 ACTIVITY_ALREADY_REVIEWED`。6. 分页、权限与业务规则
分页

- 参数：`page` 从 1 开始；`pageSize` 默认 20，最大 100。
- 无效值返回 400 INVALID_PAGINATION。
- 列表按创建时间或报名时间倒序排列；具体排序字段应在各列表实现前确认并保持稳定。
  权限
- 未登录用户不能调用任何 API，登录接口除外。
- 学生只能查看已审核活动及自己的报名记录。
- 组织者只能创建其所属社团的活动，并管理该社团活动。
- 教师可查看待审核活动并执行审核。
- 教师审核后，活动创建者可查看审核状态和意见。
- 权限检查由后端执行，禁止仅依赖 App 页面控制访问。
- 未授权访问可统一返回 404 或 403，团队选择后需在所有接口保持一致。本草案的默认约定是角色不符或归属不足返回 403，资源不存在返回 404。
  报名并发与约束
  报名由后端在数据库事务中完成：

1. 锁定或以其他等效并发安全方式读取活动记录。
2. 验证活动状态为 APPROVED。
3. 验证当前时间早于或等于报名截止时间；若团队将“截止时刻”定义为不可报名边界，则统一改为严格早于。
4. 验证学生不存在该活动的有效报名。
5. 验证有效报名人数小于 capacity。
6. 创建 REGISTERED 报名记录并提交事务。
   数据库唯一约束 (activity_id, student_id) 是防重复报名的最终保障。并发报名不能仅依赖 App 端人数显示或普通的“先查后写”。如使用取消后重新报名，需确认是恢复原记录还是创建新记录；数据库唯一键设计须与决定一致。

增加容量不得设置为低于当前有效报名人数。截止时间和容量的修改在服务端校验。
二维码

- 二维码只包含活动 ID 或不含个人信息的报名深链接。
- 扫描后 App 解析出 activityId 并调用报名 API。
- 服务端重新校验登录、活动状态、截止时间、容量和重复报名。
- 二维码不是授权凭证，也不绕过登录。

7. 本地开发、测试与部署约定
   本地开发

- 开发者使用 Docker Compose 启动 PostgreSQL；后端和 App 可分别在 IDE 中运行。
- .env.example 提供所需变量名及示例占位值，不包含真实密钥。
- Flyway 在后端启动时执行版本化迁移；迁移文件只追加，不随意修改已应用的迁移。
- 演示账号和测试数据通过明确的开发初始化方式创建，不在生产启动时无条件覆盖数据库。
- Android 模拟器访问本机服务时使用适配模拟器的主机地址；真机联调时使用开发机局域网地址。服务地址由构建配置或环境配置提供，不写死在业务代码中。
  测试
- 后端：业务规则单元测试、Ktor API 测试、数据库集成测试。
- App：ViewModel/状态处理测试，以及关键 UI 流程测试。
- 合并前至少运行后端构建和测试；App 变更需运行对应 Android 构建和测试。
- 报名测试覆盖：重复报名、满员、截止、未审核活动、已取消活动及并发报名。
- 审核测试覆盖：教师可审核、学生和组织者无权审核、驳回必须有意见。
- AI 生成的代码必须说明实际运行过的命令和结果；未运行的检查不得声称通过。
  Docker Compose 部署
- Compose 至少包含 backend 和 postgres 服务。
- PostgreSQL 使用持久化卷。
- 数据库密码、token 密钥等通过环境变量提供，不提交真实 .env。
- 后端等待数据库健康检查通过后启动，并执行 Flyway 迁移。
- 后端提供健康检查端点，例如 GET /health；该端点不返回敏感配置。
- 部署 README 说明环境变量、启动、停止、查看日志、迁移和数据备份方式。
- 手机 App 通过配置的后端 URL 访问服务；演示手机需能连通该 URL。
- 面向公网部署时使用 HTTPS；课程局域网演示需明确说明网络限制和访问地址配置方式。

8. 开始编码前需团队确认的决策
9. 活动时间字段： 活动是否需要 eventStartAt、`eventEndAt`？没有活动开始时间就无法准确设置活动提醒。建议加入开始时间，结束时间可选。
10. 提醒实现： 只做 Android 本地通知，还是本期不做提醒？提醒是否需要用户选提前分钟数？
11. 报名截止边界： 截止时间等于当前时间时，是否仍允许报名？建议规定必须早于截止时间。
12. 组织者账号与社团关系： 一个用户能否管理多个社团？社团是否由种子数据创建，还是需要管理功能？
13. 活动修改审核： 已通过活动修改地点、容量或截止时间后，是否重新进入 PENDING？建议重要字段变更需重新审核，或明确列出无需重新审核的字段。
14. 取消报名： 学生能否自行取消报名？若允许，取消后能否重新报名？
15. 报名名单隐私： 组织者可见哪些学生信息？建议仅提供完成活动管理所需的显示姓名和报名状态。
16. 演示登录： 演示账号由数据库种子数据提供，还是首次运行时创建？演示密码如何安全配置？
17. Token 机制： 课程演示使用固定演示 token、随机内存 token，还是 JWT？建议选一种并写入环境配置与接口文档。
18. 部署环境： 使用课程服务器、团队云主机还是仅局域网演示？这决定域名、HTTPS 和 App API 地址配置。
19. 审核意见可见范围： 驳回意见只对活动创建者可见，还是社团其他组织者也可见？
20. 列表排序与历史数据： 活动列表按发布时间还是活动时间排序？已结束活动是否继续展示？需要团队确定规则后写入接口契约。
