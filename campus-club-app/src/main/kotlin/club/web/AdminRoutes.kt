package club.web

import club.data.Csv
import club.data.Store
import club.model.AdminAccount
import club.model.AdminActivity
import club.model.AdminActivityStatus
import club.model.Role
import club.model.User
import club.model.adminStatus
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.encodeURLParameter
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AccountFilter(val query: String, val role: Role?, val enabled: Boolean?) {
    fun matches(account: AdminAccount): Boolean =
        (role == null || account.role == role) && (enabled == null || account.enabled == enabled) &&
            (account.name.contains(query, ignoreCase = true) || account.username.contains(query, ignoreCase = true))

    fun exportUrl(): String = filterUrl("/admin/users.csv", "q" to query, "role" to role?.name, "enabled" to enabled?.toString())
}

internal data class ActivityFilter(val query: String, val status: AdminActivityStatus?, val club: String) {
    fun matches(row: AdminActivityRow): Boolean =
        (status == null || row.status == status) && (club.isBlank() || club == row.activity.club) &&
            listOf(row.activity.title, row.activity.club, row.activity.location).any { it.contains(query, ignoreCase = true) }

    fun exportUrl(): String = filterUrl("/admin/activities.csv", "q" to query, "status" to status?.name, "club" to club)
}

internal data class AdminActivityRow(val data: AdminActivity, val status: AdminActivityStatus) {
    val activity get() = data.activity
    val confirmed get() = data.confirmed
}

private fun filterUrl(path: String, vararg filters: Pair<String, String?>): String {
    val query = filters.mapNotNull { (key, value) ->
        value?.takeIf { it.isNotEmpty() }?.let { "$key=${it.encodeURLParameter()}" }
    }.joinToString("&")
    return if (query.isEmpty()) path else "$path?$query"
}

private fun Parameters.accountFilter() = AccountFilter(
    this["q"].orEmpty().trim(),
    Role.entries.firstOrNull { it.name == this["role"] },
    this["enabled"]?.toBooleanStrictOrNull()
)

private fun Parameters.activityFilter() = ActivityFilter(
    this["q"].orEmpty().trim(),
    AdminActivityStatus.entries.firstOrNull { it.name == this["status"] },
    this["club"].orEmpty().trim()
)

private fun Store.activityRows(now: LocalDateTime = LocalDateTime.now()): List<AdminActivityRow> =
    adminActivities().map { AdminActivityRow(it, it.activity.adminStatus(now)) }

internal fun Route.adminRoutes(store: Store) {
    route("/admin") {
        adminGet("", store) { call, user ->
            val accounts = store.adminAccounts()
            val activities = store.activityRows()
            call.respondHtml { adminOverviewPage(user, accounts, activities, call.flash()) }
        }

        adminGet("/users", store) { call, user ->
            val filter = call.request.queryParameters.accountFilter()
            val accounts = store.adminAccounts().filter(filter::matches)
            call.respondHtml { adminUsersPage(user, accounts, filter, call.flash()) }
        }

        adminGet("/users.csv", store) { call, _ ->
            val filter = call.request.queryParameters.accountFilter()
            val rows = store.adminAccounts().filter(filter::matches).map {
                listOf(it.id, it.name, it.username, it.role.label, it.club, if (it.enabled) "正常" else "已停用")
            }
            call.adminCsv("users.csv", listOf("用户编号", "姓名", "账号", "身份", "社团", "账号状态"), rows)
        }

        adminGet("/users/{id}", store) { call, user ->
            val account = store.adminAccount(call.parameters["id"].orEmpty())
            if (account == null) {
                call.adminNotFound(user, "账号不存在。")
            } else {
                call.respondHtml { adminAccountPage(user, account, call.adminCsrfToken(), call.flash()) }
            }
        }

        adminPost("/users/{id}/enabled", store, "users") { call, user, id, form, reason ->
            val enabled = form["enabled"]?.toBooleanStrictOrNull()
            val message = if (enabled == null) "请选择有效的账号状态。"
            else store.setAccountEnabled(user, id, enabled, reason) ?: if (enabled) "账号已恢复。" else "账号已停用。"
            call.redirect("/admin/users/${id.encodeURLParameter()}", message)
        }

        adminPost("/users/{id}/role", store, "users") { call, user, id, form, reason ->
            val role = Role.entries.firstOrNull { it.name == form["role"] }
            val club = form["club"].orEmpty().trim()
            val message = when {
                role == null -> "请选择有效的用户身份。"
                club.length > 80 -> "社团名称最多 80 个字符。"
                else -> store.changeAccountRole(user, id, role, club, reason) ?: "身份已更新。"
            }
            call.redirect("/admin/users/${id.encodeURLParameter()}", message)
        }

        adminGet("/activities", store) { call, user ->
            val filter = call.request.queryParameters.activityFilter()
            val rows = store.activityRows()
            val clubs = rows.map { it.activity.club }.distinct().sorted()
            call.respondHtml { adminActivitiesPage(user, rows.filter(filter::matches), clubs, filter, call.flash()) }
        }

        adminGet("/activities.csv", store) { call, _ ->
            val filter = call.request.queryParameters.activityFilter()
            val rows = store.activityRows().filter(filter::matches).map {
                val a = it.activity
                listOf(
                    a.id, a.title, a.club, it.status.label, a.location, it.confirmed.toString(), a.capacity.toString(),
                    fmtFull(a.deadline), fmtFull(a.startAt), fmtFull(a.endAt)
                )
            }
            call.adminCsv(
                "activities.csv",
                listOf("活动编号", "名称", "社团", "活动状态", "地点", "有效报名", "名额", "报名截止", "开始时间", "结束时间"),
                rows
            )
        }

        adminGet("/activities/{id}", store) { call, user ->
            val data = store.adminActivity(call.parameters["id"].orEmpty())
            if (data == null) {
                call.adminNotFound(user, "活动不存在。")
            } else {
                val now = LocalDateTime.now()
                val roster = store.adminRoster(data.activity.id)
                call.respondHtml {
                    adminActivityPage(user, AdminActivityRow(data.copy(confirmed = roster.size), data.activity.adminStatus(now)),
                        roster, now, call.adminCsrfToken(), call.flash())
                }
            }
        }

        adminPost("/activities/{id}/cancel", store, "activities") { call, user, id, _, reason ->
            val message = store.adminCancelActivity(user, id, reason) ?: "活动及其有效报名已取消。"
            call.redirect("/admin/activities/${id.encodeURLParameter()}", message)
        }

        adminGet("/logs", store) { call, user ->
            val entries = store.adminLogs()
            call.respondHtml { adminLogsPage(user, entries) }
        }
    }
}

private fun Route.adminGet(path: String, store: Store, handler: suspend (ApplicationCall, User) -> Unit) {
    get(path) {
        val user = call.requireAdmin(store) ?: return@get
        withContext(Dispatchers.IO) { handler(call, user) }
    }
}

private fun Route.adminPost(
    path: String,
    store: Store,
    section: String,
    handler: suspend (ApplicationCall, User, String, Parameters, String) -> Unit
) {
    post(path) {
        val user = call.requireAdmin(store) ?: return@post
        val id = call.parameters["id"].orEmpty()
        val form = call.receiveParameters()
        val csrfToken = call.adminCsrfToken()
        if (csrfToken.isEmpty() || form["csrf"] != csrfToken) {
            call.respond(HttpStatusCode.Forbidden)
            return@post
        }
        val reason = form["reason"].orEmpty().trim()
        if (reason.isEmpty() || reason.length > 200 || form["confirmed"] != "yes") {
            call.redirect("/admin/$section/${id.encodeURLParameter()}", "请填写操作原因（最多 200 个字符）并确认操作。")
            return@post
        }
        withContext(Dispatchers.IO) { handler(call, user, id, form, reason) }
    }
}

private suspend fun ApplicationCall.requireAdmin(store: Store): User? {
    response.headers.append(HttpHeaders.CacheControl, "private, no-store")
    val user = withContext(Dispatchers.IO) { currentUser(store) }
    when {
        user == null -> redirect("/login?next=/admin")
        user.role != Role.ADMIN -> respondHtml(HttpStatusCode.Forbidden) { errorPage(user, 403, "只有管理员可以打开管理工作台。") }
        else -> return user
    }
    return null
}

private fun ApplicationCall.adminCsrfToken(): String =
    Sessions.get(request.cookies[SESSION_COOKIE])?.csrfToken.orEmpty()

private suspend fun ApplicationCall.adminNotFound(user: User, message: String) {
    respondHtml(HttpStatusCode.NotFound) { errorPage(user, 404, message) }
}

private suspend fun ApplicationCall.adminCsv(filename: String, columns: List<String>, rows: List<List<String>>) {
    val csv = buildString {
        append('\uFEFF') // Windows 上用 Excel 打开时识别 UTF-8。
        appendLine(Csv.encodeLine(columns))
        rows.forEach { row ->
            appendLine(Csv.encodeLine(row.map { value ->
                val safe = value.replace('\r', '\n')
                if (safe.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$safe" else safe
            }))
        }
    }
    response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"$filename\"")
    respondText(csv, ContentType("text", "csv").withCharset(Charsets.UTF_8))
}
