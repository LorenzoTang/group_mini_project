package club.data

import club.model.Activity
import club.model.ActivityStatus
import club.model.AdminAccount
import club.model.AdminAction
import club.model.AdminActivity
import club.model.AdminLog
import club.model.AdminRegistration
import club.model.Registration
import club.model.RegistrationStatus
import club.model.Role
import club.model.User
import club.model.canAdminCancel
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * PostgreSQL 版仓储。
 *
 * 连接信息从环境变量读取（都有默认值，方便本地跑）：
 *   DB_URL      jdbc:postgresql://localhost:5432/campus_club
 *   DB_USER     postgres
 *   DB_PASSWORD postgres
 *
 * 启动时自动建表、建序列；表为空时优先从旧的 CSV（users.csv / activities.csv /
 * registrations.csv）导入一次，没有 CSV 才写演示种子数据。
 *
 * 报名用「事务 + SELECT ... FOR UPDATE」锁住活动行，保证并发下不会超卖。
 */
class Store(
    val dir: Path,
    private val url: String = System.getenv("DB_URL") ?: "jdbc:postgresql://localhost:5432/campus_club",
    private val user: String = System.getenv("DB_USER") ?: "postgres",
    private val password: String = System.getenv("DB_PASSWORD") ?: "postgres"
) {

    private val dataSource: HikariDataSource = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            maximumPoolSize = 5
            minimumIdle = 1
            connectionTimeout = 10_000
            poolName = "campus-club"
        }
    )

    init {
        Files.createDirectories(dir) // 头像仍然存文件系统
        createSchema()
        val userCount = withConn { c -> scalar(c, "SELECT COUNT(*) FROM users") }
        if (userCount == 0) {
            if (!importFromCsv()) seed()
        }
        resetSequences()
    }

    // ---------- 查询 ----------

    fun user(id: String): User? = withConn { c ->
        query(c, "$USER_COLUMNS WHERE id = ?", id, mapper = ::toUser).firstOrNull()
    }

    fun userByUsername(username: String): User? = withConn { c ->
        query(c, "$USER_COLUMNS WHERE lower(username) = lower(?)", username.trim(), mapper = ::toUser).firstOrNull()
    }

    fun activity(id: String): Activity? = withConn { c ->
        query(c, "$ACTIVITY_COLUMNS WHERE id = ?", id, mapper = ::toActivity).firstOrNull()
    }

    /** 列表页用：全部活动（调用方自己过滤/排序）。 */
    val activities: List<Activity>
        get() = withConn { c -> query(c, ACTIVITY_COLUMNS, mapper = ::toActivity) }

    fun activitiesOf(organizerId: String): List<Activity> = withConn { c ->
        query(c, "$ACTIVITY_COLUMNS WHERE organizer_id = ?", organizerId, mapper = ::toActivity)
    }

    fun pendingActivities(): List<Activity> = withConn { c ->
        query(c, "$ACTIVITY_COLUMNS WHERE status = 'PENDING'", mapper = ::toActivity)
    }

    fun confirmedRegistrations(activityId: String): List<Registration> = withConn { c ->
        query(
            c, "$REGISTRATION_COLUMNS WHERE activity_id = ? AND status = 'CONFIRMED'",
            activityId, mapper = ::toRegistration
        )
    }

    fun confirmedCount(activityId: String): Int = withConn { c -> confirmedCount(c, activityId) }

    private fun confirmedCount(c: Connection, activityId: String): Int =
        scalar(c, "SELECT COUNT(*) FROM registrations WHERE activity_id = ? AND status = 'CONFIRMED'", activityId)

    fun registrationOf(activityId: String, userId: String): Registration? = withConn { c ->
        query(
            c, "$REGISTRATION_COLUMNS WHERE activity_id = ? AND user_id = ?",
            activityId, userId, mapper = ::toRegistration
        ).firstOrNull()
    }

    fun registrationsOf(userId: String): List<Registration> = withConn { c ->
        query(c, "$REGISTRATION_COLUMNS WHERE user_id = ? ORDER BY created_at DESC", userId, mapper = ::toRegistration)
    }

    // ---------- 管理员 ----------

    fun ensureAdmin(username: String, password: String) = tx { c ->
        require(Regex("[a-zA-Z0-9_]{3,20}").matches(username)) { "APP_ADMIN_USERNAME 格式不正确" }
        require(password.length in 12..256 && password.isNotBlank()) { "APP_ADMIN_PASSWORD 需为 12–256 个字符" }
        val existing = query(c, "$USER_COLUMNS WHERE lower(username) = lower(?)", username, mapper = ::toUser)
            .firstOrNull()
        check(existing == null || existing.role == Role.ADMIN) { "管理员账号名称已被占用，请更换 APP_ADMIN_USERNAME" }
        if (existing == null) {
            val id = "U" + nextVal(c, "user_seq").toString().padStart(3, '0')
            exec(
                c, "INSERT INTO users(id, name, username, password, role) VALUES(?,?,?,?,?)",
                id, Role.ADMIN.label, username.lowercase(), AdminPasswords.hash(password), Role.ADMIN.name
            )
        }
    }

    fun adminAccounts(): List<AdminAccount> = withConn { c ->
        query(c, "$ADMIN_ACCOUNTS ORDER BY lower(username), id", mapper = ::toAdminAccount)
    }

    fun adminAccount(id: String): AdminAccount? = withConn { c ->
        query(c, "$ADMIN_ACCOUNTS WHERE id = ?", id, mapper = ::toAdminAccount).firstOrNull()
    }

    fun adminActivities(): List<AdminActivity> = withConn { c ->
        query(c, "$ADMIN_ACTIVITIES ORDER BY a.start_at DESC, a.id", mapper = ::toAdminActivity)
    }

    fun adminActivity(id: String): AdminActivity? = withConn { c ->
        query(c, "$ADMIN_ACTIVITIES WHERE a.id = ?", id, mapper = ::toAdminActivity).firstOrNull()
    }

    fun adminRoster(id: String): List<AdminRegistration> = withConn { c ->
        query(
            c, """
            SELECT u.name, u.username, r.created_at
              FROM registrations r
              JOIN users u ON u.id = r.user_id
              JOIN activities a ON a.id = r.activity_id
             WHERE r.activity_id = ? AND r.status = 'CONFIRMED' AND a.status <> 'CANCELLED'
             ORDER BY r.created_at, r.id
            """.trimIndent(), id
        ) { AdminRegistration(it.getString("name"), it.getString("username"), it.getObject("created_at", LocalDateTime::class.java)) }
    }

    fun adminLogs(): List<AdminLog> = withConn { c ->
        query(c, "SELECT * FROM admin_audit ORDER BY id DESC") {
            AdminLog(
                it.getString("actor_username"), AdminAction.valueOf(it.getString("action")),
                it.getString("target_id"), it.getString("target_name"), it.getString("change"),
                it.getString("reason"), it.getObject("created_at", LocalDateTime::class.java)
            )
        }
    }

    fun adminCancelActivity(actor: User, id: String, reason: String): String? = tx { c ->
        val activity = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", id, mapper = ::toActivity).firstOrNull()
            ?: return@tx "活动不存在。"
        val now = LocalDateTime.now()
        if (!activity.canAdminCancel(now)) return@tx "只能取消待审核或尚未结束的已发布活动。"
        updateActivity(c, activity.copy(status = ActivityStatus.CANCELLED))
        val count = exec(c, "UPDATE registrations SET status = 'CANCELLED' WHERE activity_id = ? AND status = 'CONFIRMED'", id)
        recordAdminAction(c, actor, AdminAction.CANCEL_ACTIVITY, id, activity.title, "已取消，作废 ${count} 条有效报名", reason, now)
        null
    }

    fun setAccountEnabled(actor: User, id: String, enabled: Boolean, reason: String): String? = tx { c ->
        val target = query(c, "$ADMIN_ACCOUNTS WHERE id = ? FOR UPDATE", id, mapper = ::toAdminAccount).firstOrNull()
            ?: return@tx "账号不存在。"
        if (target.role == Role.ADMIN) return@tx "管理员账号由项目方维护。"
        if (target.enabled == enabled) return@tx "账号已经处于该状态。"
        exec(c, "UPDATE users SET enabled = ?, session_version = session_version + 1 WHERE id = ?", enabled, id)
        val action = if (enabled) AdminAction.ENABLE_ACCOUNT else AdminAction.DISABLE_ACCOUNT
        recordAdminAction(c, actor, action, id, target.username, action.label, reason, LocalDateTime.now())
        null
    }

    fun changeAccountRole(actor: User, id: String, role: Role, club: String, reason: String): String? = tx { c ->
        val target = query(c, "$ADMIN_ACCOUNTS WHERE id = ? FOR UPDATE", id, mapper = ::toAdminAccount).firstOrNull()
            ?: return@tx "账号不存在。"
        if (target.role == Role.ADMIN || role == Role.ADMIN) return@tx "管理员账号由项目方维护。"
        if (target.role == role) return@tx "账号已经是该身份。"
        val newClub = if (role == Role.ORGANIZER) club.ifBlank { target.club } else target.club
        if (role == Role.ORGANIZER && newClub.isBlank()) return@tx "设为组织者时，请填写所属社团。"
        exec(c, "UPDATE users SET role = ?, club = ?, session_version = session_version + 1 WHERE id = ?", role.name, newClub, id)
        val change = "${target.role.label} → ${role.label}" +
            if (role == Role.ORGANIZER) "（$newClub）" else ""
        recordAdminAction(c, actor, AdminAction.CHANGE_ROLE, id, target.username, change, reason, LocalDateTime.now())
        null
    }

    private fun recordAdminAction(
        c: Connection, actor: User, action: AdminAction, targetId: String, targetName: String,
        change: String, reason: String, createdAt: LocalDateTime
    ) {
        exec(
            c, "INSERT INTO admin_audit(actor_id, actor_username, action, target_id, target_name, change, reason, created_at) VALUES(?,?,?,?,?,?,?,?)",
            actor.id, actor.username, action.name, targetId, targetName, change, reason, createdAt
        )
    }

    // ---------- 学生：报名 / 取消 ----------

    /** 成功返回 null，失败返回给用户看的错误信息。 */
    fun register(activityId: String, userId: String, now: LocalDateTime = LocalDateTime.now()): String? = tx { c ->
        // 锁住这一行：并发报名时，第二个请求会等第一个提交后再读名额
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity).firstOrNull()
            ?: return@tx "活动不存在"
        if (a.effectiveStatus(now) != ActivityStatus.PUBLISHED) return@tx "该活动当前不可报名"
        if (now.isAfter(a.deadline)) return@tx "报名已于 ${fmt(a.deadline)} 截止"
        if (confirmedCount(c, a.id) >= a.capacity) return@tx "名额已满（上限 ${a.capacity} 人）"

        val existing = query(
            c, "$REGISTRATION_COLUMNS WHERE activity_id = ? AND user_id = ?",
            a.id, userId, mapper = ::toRegistration
        ).firstOrNull()
        if (existing?.status == RegistrationStatus.CONFIRMED) return@tx "你已经报名过这个活动了"

        if (existing == null) {
            exec(
                c,
                "INSERT INTO registrations(id, activity_id, user_id, status, created_at) VALUES(?,?,?,?,?)",
                "R" + nextVal(c, "registration_seq").toString().padStart(3, '0'),
                a.id, userId, RegistrationStatus.CONFIRMED.name, now
            )
        } else {
            exec(
                c,
                "UPDATE registrations SET status = ?, created_at = ? WHERE id = ?",
                RegistrationStatus.CONFIRMED.name, now, existing.id
            )
        }
        null
    }

    fun cancelRegistration(registrationId: String, userId: String): String? = tx { c ->
        val r = query(c, "$REGISTRATION_COLUMNS WHERE id = ? FOR UPDATE", registrationId, mapper = ::toRegistration)
            .firstOrNull() ?: return@tx "报名记录不存在"
        if (r.userId != userId) return@tx "只能取消自己的报名"
        if (r.status != RegistrationStatus.CONFIRMED) return@tx "这条报名已经取消了"
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ?", r.activityId, mapper = ::toActivity).firstOrNull()
        if (a != null && LocalDateTime.now().isAfter(a.startAt)) return@tx "活动已开始，不能取消报名"
        exec(c, "UPDATE registrations SET status = ? WHERE id = ?", RegistrationStatus.CANCELLED.name, r.id)
        null
    }

    // ---------- 组织者 ----------

    fun createActivity(a: Activity): Activity = tx { c ->
        val id = "A" + nextVal(c, "activity_seq").toString().padStart(3, '0')
        exec(
            c,
            """
            INSERT INTO activities(id, title, club, description, location, requirements, capacity,
                                   deadline, start_at, end_at, organizer_id, status, review_note, created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """.trimIndent(),
            id, a.title, a.club, a.description, a.location, a.requirements, a.capacity,
            a.deadline, a.startAt, a.endAt, a.organizerId, a.status.name, a.reviewNote, a.createdAt
        )
        a.copy(id = id)
    }

    fun submitForReview(activityId: String, organizerId: String): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.organizerId != organizerId) return@tx "只能提交自己社团的活动"
        if (a.status != ActivityStatus.DRAFT && a.status != ActivityStatus.REJECTED) {
            return@tx "只有草稿或被驳回的活动可以提交审核"
        }
        updateActivity(c, a.copy(status = ActivityStatus.PENDING, reviewNote = ""))
        null
    }

    fun extendDeadline(activityId: String, organizerId: String, newDeadline: LocalDateTime): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.organizerId != organizerId) return@tx "只能修改自己社团的活动"
        if (a.status == ActivityStatus.CANCELLED || a.status == ActivityStatus.FINISHED) {
            return@tx "活动已取消或结束，不能修改"
        }
        if (!newDeadline.isAfter(LocalDateTime.now())) return@tx "新的截止时间必须晚于现在"
        if (newDeadline.isAfter(a.startAt)) return@tx "报名截止时间不能晚于活动开始时间"
        updateActivity(c, a.copy(deadline = newDeadline))
        null
    }

    fun changeCapacity(activityId: String, organizerId: String, newCapacity: Int): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.organizerId != organizerId) return@tx "只能修改自己社团的活动"
        if (newCapacity < 1) return@tx "人数上限至少为 1"
        if (newCapacity < confirmedCount(c, a.id)) {
            return@tx "人数上限不能小于已报名人数（${confirmedCount(c, a.id)}）"
        }
        updateActivity(c, a.copy(capacity = newCapacity))
        null
    }

    fun changeLocation(activityId: String, organizerId: String, newLocation: String): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.organizerId != organizerId) return@tx "只能修改自己社团的活动"
        if (newLocation.isBlank()) return@tx "地点不能为空"
        updateActivity(c, a.copy(location = newLocation.trim()))
        null
    }

    fun cancelActivity(activityId: String, organizerId: String): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.organizerId != organizerId) return@tx "只能取消自己社团的活动"
        if (a.status != ActivityStatus.PUBLISHED && a.status != ActivityStatus.PENDING) {
            return@tx "只有已发布或待审核的活动可以取消"
        }
        updateActivity(c, a.copy(status = ActivityStatus.CANCELLED))
        null
    }

    // ---------- 教师 ----------

    fun approve(activityId: String): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.status != ActivityStatus.PENDING) return@tx "只有待审核的活动可以审批"
        updateActivity(c, a.copy(status = ActivityStatus.PUBLISHED, reviewNote = ""))
        null
    }

    fun reject(activityId: String, reason: String): String? = tx { c ->
        val a = query(c, "$ACTIVITY_COLUMNS WHERE id = ? FOR UPDATE", activityId, mapper = ::toActivity)
            .firstOrNull() ?: return@tx "活动不存在"
        if (a.status != ActivityStatus.PENDING) return@tx "只有待审核的活动可以审批"
        if (reason.isBlank()) return@tx "驳回必须填写原因"
        updateActivity(c, a.copy(status = ActivityStatus.REJECTED, reviewNote = reason.trim()))
        null
    }

    /** 注册新用户。用户名已存在时返回 null（路由层会把它转成提示）。 */
    fun createUser(name: String, username: String, password: String, role: Role, club: String): User? = tx { c ->
        val id = "U" + nextVal(c, "user_seq").toString().padStart(3, '0')
        val inserted = exec(
            c,
            "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING",
            id, name.trim(), username.trim().lowercase(), password, role.name, club.trim()
        )
        if (inserted == 0) null
        else User(id, name.trim(), username.trim().lowercase(), password, role, club.trim())
    }

    // ---------- 内部：连接与 SQL ----------

    private fun <T> withConn(block: (Connection) -> T): T = dataSource.connection.use(block)

    private fun <T> tx(block: (Connection) -> T): T = withConn { c ->
        val previous = c.autoCommit
        c.autoCommit = false
        try {
            val result = block(c)
            c.commit()
            result
        } catch (e: Throwable) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = previous
        }
    }

    private fun createSchema() {
        val statements = listOf(
            """
            CREATE TABLE IF NOT EXISTS users (
                id       TEXT PRIMARY KEY,
                name     TEXT NOT NULL,
                username TEXT NOT NULL,
                password TEXT NOT NULL,
                role     TEXT NOT NULL,
                club     TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS ux_users_username ON users (lower(username))",
            "ALTER TABLE users ADD COLUMN IF NOT EXISTS enabled BOOLEAN NOT NULL DEFAULT TRUE",
            "ALTER TABLE users ADD COLUMN IF NOT EXISTS session_version BIGINT NOT NULL DEFAULT 0",
            """
            CREATE TABLE IF NOT EXISTS admin_audit (
                id BIGSERIAL PRIMARY KEY,
                actor_id TEXT NOT NULL REFERENCES users(id),
                actor_username TEXT NOT NULL,
                action TEXT NOT NULL,
                target_id TEXT NOT NULL,
                target_name TEXT NOT NULL,
                change TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at TIMESTAMP NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS activities (
                id           TEXT PRIMARY KEY,
                title        TEXT NOT NULL,
                club         TEXT NOT NULL,
                description  TEXT NOT NULL,
                location     TEXT NOT NULL,
                requirements TEXT NOT NULL,
                capacity     INTEGER NOT NULL CHECK (capacity > 0),
                deadline     TIMESTAMP NOT NULL,
                start_at     TIMESTAMP NOT NULL,
                end_at       TIMESTAMP NOT NULL,
                organizer_id TEXT NOT NULL REFERENCES users(id),
                status       TEXT NOT NULL,
                review_note  TEXT NOT NULL DEFAULT '',
                created_at   TIMESTAMP NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS idx_activities_status ON activities(status)",
            "CREATE INDEX IF NOT EXISTS idx_activities_organizer ON activities(organizer_id)",
            """
            CREATE TABLE IF NOT EXISTS registrations (
                id          TEXT PRIMARY KEY,
                activity_id TEXT NOT NULL REFERENCES activities(id),
                user_id     TEXT NOT NULL REFERENCES users(id),
                status      TEXT NOT NULL,
                created_at  TIMESTAMP NOT NULL,
                UNIQUE (activity_id, user_id)
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS idx_registrations_user ON registrations(user_id)",
            "CREATE SEQUENCE IF NOT EXISTS user_seq",
            "CREATE SEQUENCE IF NOT EXISTS activity_seq",
            "CREATE SEQUENCE IF NOT EXISTS registration_seq"
        )
        withConn { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } }
    }

    private fun resetSequences() {
        withConn { c ->
            listOf("user_seq" to "users", "activity_seq" to "activities", "registration_seq" to "registrations")
                .forEach { (seq, table) ->
                    query(
                        c,
                        "SELECT setval('$seq', COALESCE((SELECT MAX(CAST(SUBSTR(id,2) AS INTEGER)) FROM $table), 0) + 1, false)",
                        mapper = { it.getLong(1) }
                    )
                }
        }
    }

    private fun updateActivity(c: Connection, a: Activity) {
        exec(
            c,
            """
            UPDATE activities
               SET title = ?, club = ?, description = ?, location = ?, requirements = ?,
                   capacity = ?, deadline = ?, start_at = ?, end_at = ?,
                   organizer_id = ?, status = ?, review_note = ?
             WHERE id = ?
            """.trimIndent(),
            a.title, a.club, a.description, a.location, a.requirements, a.capacity,
            a.deadline, a.startAt, a.endAt, a.organizerId, a.status.name, a.reviewNote, a.id
        )
    }

    private fun nextVal(c: Connection, sequence: String): Long =
        query(c, "SELECT nextval('$sequence')", mapper = { it.getLong(1) }).first()

    private fun <T> query(c: Connection, sql: String, vararg args: Any?, mapper: (ResultSet) -> T): List<T> =
        c.prepareStatement(sql).use { ps ->
            bind(ps, args)
            ps.executeQuery().use { rs ->
                val out = ArrayList<T>()
                while (rs.next()) out += mapper(rs)
                out
            }
        }

    private fun scalar(c: Connection, sql: String, vararg args: Any?): Int =
        c.prepareStatement(sql).use { ps ->
            bind(ps, args)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    private fun exec(c: Connection, sql: String, vararg args: Any?): Int =
        c.prepareStatement(sql).use { ps ->
            bind(ps, args)
            ps.executeUpdate()
        }

    private fun bind(ps: PreparedStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, value -> ps.setObject(i + 1, value) }
    }

    // ---------- 内部：行映射 ----------

    private fun toUser(rs: ResultSet) = User(
        id = rs.getString("id"),
        name = rs.getString("name"),
        username = rs.getString("username"),
        password = rs.getString("password"),
        role = Role.valueOf(rs.getString("role")),
        club = rs.getString("club"),
        enabled = rs.getBoolean("enabled"),
        sessionVersion = rs.getLong("session_version")
    )

    private fun toAdminAccount(rs: ResultSet) = AdminAccount(
        rs.getString("id"), rs.getString("name"), rs.getString("username"),
        Role.valueOf(rs.getString("role")), rs.getString("club"), rs.getBoolean("enabled")
    )

    private fun toAdminActivity(rs: ResultSet) = AdminActivity(toActivity(rs), rs.getInt("confirmed"))

    private fun toActivity(rs: ResultSet) = Activity(
        id = rs.getString("id"),
        title = rs.getString("title"),
        club = rs.getString("club"),
        description = rs.getString("description"),
        location = rs.getString("location"),
        requirements = rs.getString("requirements"),
        capacity = rs.getInt("capacity"),
        deadline = rs.getObject("deadline", LocalDateTime::class.java),
        startAt = rs.getObject("start_at", LocalDateTime::class.java),
        endAt = rs.getObject("end_at", LocalDateTime::class.java),
        organizerId = rs.getString("organizer_id"),
        status = ActivityStatus.valueOf(rs.getString("status")),
        reviewNote = rs.getString("review_note"),
        createdAt = rs.getObject("created_at", LocalDateTime::class.java)
    )

    private fun toRegistration(rs: ResultSet) = Registration(
        id = rs.getString("id"),
        activityId = rs.getString("activity_id"),
        userId = rs.getString("user_id"),
        status = RegistrationStatus.valueOf(rs.getString("status")),
        createdAt = rs.getObject("created_at", LocalDateTime::class.java)
    )

    // ---------- 首次启动：从 CSV 导入，或写种子数据 ----------

    private fun importFromCsv(): Boolean {
        val usersFile = dir.resolve("users.csv")
        val activitiesFile = dir.resolve("activities.csv")
        val registrationsFile = dir.resolve("registrations.csv")
        if (!Files.exists(usersFile)) return false

        return tx { c ->
            var imported = false

            Files.readAllLines(usersFile, Charsets.UTF_8).drop(1).filter { it.isNotBlank() }.forEach { line ->
                val f = Csv.parseLine(line)
                if (f.size >= 6 && runCatching { Role.valueOf(f[4]) }.isSuccess) {
                    runCatching {
                        exec(
                            c,
                            "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                                "ON CONFLICT DO NOTHING",
                            f[0], f[1], f[2], f[3], f[4], f[5]
                        )
                    }
                    imported = true
                }
            }

            if (Files.exists(activitiesFile)) {
                Files.readAllLines(activitiesFile, Charsets.UTF_8).drop(1).filter { it.isNotBlank() }.forEach { line ->
                    val f = Csv.parseLine(line)
                    if (f.size >= 14 && runCatching { ActivityStatus.valueOf(f[11]) }.isSuccess) {
                        runCatching {
                            exec(
                                c,
                                """
                                INSERT INTO activities(id, title, club, description, location, requirements,
                                    capacity, deadline, start_at, end_at, organizer_id, status, review_note, created_at)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                ON CONFLICT DO NOTHING
                                """.trimIndent(),
                                f[0], f[1], f[2], f[3], f[4], f[5], f[6].toIntOrNull() ?: 0,
                                parseTime(f[7]), parseTime(f[8]), parseTime(f[9]), f[10], f[11], f[12], parseTime(f[13])
                            )
                        }
                        imported = true
                    }
                }
            }

            if (Files.exists(registrationsFile)) {
                Files.readAllLines(registrationsFile, Charsets.UTF_8).drop(1).filter { it.isNotBlank() }.forEach { line ->
                    val f = Csv.parseLine(line)
                    if (f.size >= 5 && runCatching { RegistrationStatus.valueOf(f[3]) }.isSuccess) {
                        runCatching {
                            exec(
                                c,
                                "INSERT INTO registrations(id, activity_id, user_id, status, created_at) " +
                                    "VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",
                                f[0], f[1], f[2], f[3], parseTime(f[4])
                            )
                        }
                        imported = true
                    }
                }
            }

            imported
        }
    }

    private fun seed() {
        val now = LocalDateTime.now().withSecond(0).withNano(0).withMinute(0)
        tx { c ->
            exec(c, "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "U001", "张三", "student1", "123456", Role.STUDENT.name, "")
            exec(c, "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "U002", "李四", "student2", "123456", Role.STUDENT.name, "")
            exec(c, "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "U003", "王五", "organizer1", "123456", Role.ORGANIZER.name, "摄影协会")
            exec(c, "INSERT INTO users(id, name, username, password, role, club) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "U004", "赵老师", "teacher1", "123456", Role.TEACHER.name, "")

            insertSeedActivity(c, Activity(
                "A001", "秋日校园人像摄影外拍", "摄影协会",
                "由摄影协会带队，在犀浦校区银杏大道进行人像外拍实践。\n现场提供反光板与基础布光指导，欢迎带相机或手机参加。",
                "犀浦校区 银杏大道", "自带相机或手机；穿深色外套（当模特用）", 20,
                now.plusDays(3).withHour(18), now.plusDays(5).withHour(14), now.plusDays(5).withHour(17),
                "U003", ActivityStatus.PUBLISHED, "", now.minusDays(2)
            ))
            insertSeedActivity(c, Activity(
                "A002", "ACM 校队选拔宣讲会", "ACM 竞赛协会",
                "介绍校队训练体系、选拔流程与往年赛题，现场答疑。",
                "图书馆 报告厅 201", "对算法竞赛感兴趣即可，无需基础", 120,
                now.plusDays(1).withHour(20), now.plusDays(2).withHour(19), now.plusDays(2).withHour(21),
                "U003", ActivityStatus.PUBLISHED, "", now.minusDays(1)
            ))
            insertSeedActivity(c, Activity(
                "A003", "吉他社迎新音乐会", "吉他社",
                "迎新专场，含指弹、弹唱与乐队合奏。",
                "大学生活动中心 剧场", "无", 200,
                now.plusDays(6).withHour(12), now.plusDays(8).withHour(19), now.plusDays(8).withHour(21),
                "U003", ActivityStatus.PENDING, "", now
            ))

            exec(c, "INSERT INTO registrations(id, activity_id, user_id, status, created_at) VALUES(?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "R001", "A001", "U001", RegistrationStatus.CONFIRMED.name, now.minusHours(5))
            exec(c, "INSERT INTO registrations(id, activity_id, user_id, status, created_at) VALUES(?,?,?,?,?) " +
                "ON CONFLICT DO NOTHING", "R002", "A001", "U002", RegistrationStatus.CONFIRMED.name, now.minusHours(3))
        }
    }

    private fun insertSeedActivity(c: Connection, a: Activity) {
        exec(
            c,
            """
            INSERT INTO activities(id, title, club, description, location, requirements,
                capacity, deadline, start_at, end_at, organizer_id, status, review_note, created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """.trimIndent(),
            a.id, a.title, a.club, a.description, a.location, a.requirements, a.capacity,
            a.deadline, a.startAt, a.endAt, a.organizerId, a.status.name, a.reviewNote, a.createdAt
        )
    }

    companion object {
        private const val USER_COLUMNS = "SELECT id, name, username, password, role, club, enabled, session_version FROM users"
        private const val ADMIN_ACCOUNTS = "SELECT id, name, username, role, club, enabled FROM users"
        private const val ADMIN_ACTIVITIES =
            "SELECT a.*, CASE WHEN a.status = 'CANCELLED' THEN 0 ELSE " +
                "(SELECT COUNT(*) FROM registrations r WHERE r.activity_id = a.id AND r.status = 'CONFIRMED') END AS confirmed FROM activities a"
        private const val ACTIVITY_COLUMNS =
            "SELECT id, title, club, description, location, requirements, capacity, deadline, " +
                "start_at, end_at, organizer_id, status, review_note, created_at FROM activities"
        private const val REGISTRATION_COLUMNS =
            "SELECT id, activity_id, user_id, status, created_at FROM registrations"

        private val FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

        fun fmt(t: LocalDateTime): String = t.format(FORMAT)

        fun parseTime(text: String): LocalDateTime = LocalDateTime.parse(text, FORMAT)
    }
}
