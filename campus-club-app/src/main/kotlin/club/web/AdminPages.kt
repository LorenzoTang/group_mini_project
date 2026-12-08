package club.web

import club.model.AdminAccount
import club.model.AdminAction
import club.model.AdminActivityStatus
import club.model.AdminLog
import club.model.AdminRegistration
import club.model.Role
import club.model.User
import club.model.canAdminCancel
import io.ktor.http.encodeURLParameter
import java.time.LocalDateTime
import kotlinx.html.*

private enum class AdminSection(val label: String, val url: String) {
    OVERVIEW("总览", "/admin"),
    USERS("用户", "/admin/users"),
    ACTIVITIES("活动", "/admin/activities"),
    LOGS("操作记录", "/admin/logs")
}

private fun HTML.adminPage(
    user: User, section: AdminSection, title: String, flash: String? = null, content: FlowContent.() -> Unit
) = page(user, title, active = "admin", flash = flash) {
    nav("admin-nav") {
        attributes["aria-label"] = "管理工作台"
        AdminSection.entries.forEach { item ->
            a(href = item.url) {
                if (section == item) attributes["aria-current"] = "page"
                +item.label
            }
        }
    }
    h1(classes = "admin-title") { +title }
    content()
}

internal fun HTML.adminOverviewPage(user: User, accounts: List<AdminAccount>, activities: List<AdminActivityRow>, flash: String?) =
    adminPage(user, AdminSection.OVERVIEW, "管理总览", flash) {
        val roles = accounts.groupingBy { it.role }.eachCount()
        val states = activities.groupingBy { it.status }.eachCount()
        div("admin-metrics admin-totals") {
            adminMetric("用户总数", accounts.size, "/admin/users")
            adminMetric("活动总数", activities.size, "/admin/activities")
            adminMetric("有效报名", activities.sumOf { it.confirmed }, "/admin/activities")
        }
        section("admin-section") {
            h2 { +"用户身份" }
            div("admin-metrics") {
                Role.entries.forEach { role ->
                    adminMetric(role.label, roles[role] ?: 0, "/admin/users?role=${role.name}")
                }
            }
        }
        section("admin-section") {
            h2 { +"活动状态" }
            div("admin-metrics") {
                AdminActivityStatus.entries.forEach { status ->
                    adminMetric(status.label, states[status] ?: 0, "/admin/activities?status=${status.name}")
                }
            }
        }
    }

private fun FlowContent.adminMetric(label: String, count: Int, url: String) {
    a(href = url, classes = "admin-metric") {
        span { +label }
        strong { +count.toString() }
    }
}

internal fun HTML.adminUsersPage(user: User, accounts: List<AdminAccount>, filter: AccountFilter, flash: String?) =
    adminPage(user, AdminSection.USERS, "用户列表", flash) {
        form(action = "/admin/users", method = FormMethod.get, classes = "admin-filters") {
            adminSearch("姓名或账号", filter.query)
            label {
                +"身份"
                select {
                    name = "role"
                    adminOption("", "全部身份", filter.role == null)
                    Role.entries.forEach { adminOption(it.name, it.label, it == filter.role) }
                }
            }
            label {
                +"账号状态"
                select {
                    name = "enabled"
                    adminOption("", "全部状态", filter.enabled == null)
                    adminOption("true", "正常", filter.enabled == true)
                    adminOption("false", "已停用", filter.enabled == false)
                }
            }
            adminFilterActions(filter.exportUrl())
        }
        p("muted") { +"共 ${accounts.size} 位用户" }
        if (accounts.isEmpty()) empty("没有符合条件的用户。")
        div("stack") {
            accounts.forEach { account ->
                a(href = "/admin/users/${account.id.encodeURLParameter()}", classes = "admin-row") {
                    div {
                        h3 { +account.name }
                        p("meta") { +listOf(account.username, account.role.label, account.club).filter { it.isNotBlank() }.joinToString(" · ") }
                    }
                    accountBadge(account)
                }
            }
        }
    }

internal fun HTML.adminActivitiesPage(
    user: User, activities: List<AdminActivityRow>, clubs: List<String>, filter: ActivityFilter, flash: String?
) = adminPage(user, AdminSection.ACTIVITIES, "全站活动", flash) {
    form(action = "/admin/activities", method = FormMethod.get, classes = "admin-filters") {
        adminSearch("活动、社团或地点", filter.query)
        label {
            +"活动状态"
            select {
                name = "status"
                adminOption("", "全部状态", filter.status == null)
                AdminActivityStatus.entries.forEach { adminOption(it.name, it.label, it == filter.status) }
            }
        }
        label {
            +"社团"
            select {
                name = "club"
                adminOption("", "全部社团", filter.club.isBlank())
                clubs.forEach { adminOption(it, it, it == filter.club) }
            }
        }
        adminFilterActions(filter.exportUrl())
    }
    p("muted") { +"共 ${activities.size} 场活动" }
    if (activities.isEmpty()) empty("没有符合条件的活动。")
    div("stack") {
        activities.forEach { row ->
            val activity = row.activity
            a(href = "/admin/activities/${activity.id.encodeURLParameter()}", classes = "admin-row") {
                div {
                    h3 { +activity.title }
                    p("meta") { +"${activity.club} · ${fmtFull(activity.startAt)}" }
                    p("meta") { +"有效报名 ${row.confirmed} / ${activity.capacity}" }
                }
                div("admin-statuses") {
                    adminStatusBadge(row.status)
                    if (row.status == AdminActivityStatus.OPEN && row.confirmed >= activity.capacity) {
                        span("badge s-pending") { +"名额已满" }
                    }
                }
            }
        }
    }
}

private fun FORM.adminSearch(label: String, query: String) {
    label {
        +label
        input(type = InputType.search, name = "q") { value = query }
    }
}

private fun SELECT.adminOption(value: String, text: String, selected: Boolean) {
    option {
        this.value = value
        this.selected = selected
        +text
    }
}

private fun FORM.adminFilterActions(exportUrl: String) {
    div("admin-filter-actions") {
        button(type = ButtonType.submit, classes = "btn") { +"筛选" }
        a(href = exportUrl, classes = "btn btn-ghost") { +"导出 CSV" }
    }
}

private fun FlowContent.accountBadge(account: AdminAccount) {
    span(if (account.enabled) "badge s-published" else "badge s-cancelled") {
        +(if (account.enabled) "正常" else "已停用")
    }
}

private fun FlowContent.adminStatusBadge(status: AdminActivityStatus) {
    val tone = when (status) {
        AdminActivityStatus.OPEN, AdminActivityStatus.IN_PROGRESS -> "s-published"
        AdminActivityStatus.PENDING, AdminActivityStatus.UPCOMING -> "s-pending"
        AdminActivityStatus.REJECTED -> "s-rejected"
        else -> "s-finished"
    }
    span("badge $tone") { +status.label }
}

internal fun HTML.adminAccountPage(user: User, account: AdminAccount, csrfToken: String, flash: String?) =
    adminPage(user, AdminSection.USERS, account.name, flash) {
        a(href = "/admin/users", classes = "back") { +"← 返回用户列表" }
        accountBadge(account)
        div("facts") {
            adminFact("账号", account.username)
            adminFact("身份", account.role.label)
            adminFact("社团", account.club.ifBlank { "—" })
        }
        if (account.role == Role.ADMIN) {
            p("muted") { +"管理员账号由项目方维护。" }
        } else {
            val path = "/admin/users/${account.id.encodeURLParameter()}"
            val label = if (account.enabled) "停用账号" else "恢复账号"
            div("manage-grid") {
                section("panel admin-operation") {
                    h2 { +label }
                    p("muted") {
                        +(if (account.enabled) "停用后，该账号的登录会话会失效。" else "恢复后，用户可重新登录。")
                    }
                    form(action = "$path/enabled", method = FormMethod.post) {
                        input(type = InputType.hidden, name = "enabled") { value = (!account.enabled).toString() }
                        adminConfirmation(csrfToken, label, dangerous = account.enabled)
                    }
                }
                section("panel admin-operation") {
                    h2 { +"调整身份" }
                    form(action = "$path/role", method = FormMethod.post) {
                        label {
                            +"新身份"
                            select {
                                name = "role"
                                required = true
                                adminOption("", "选择新身份", true)
                                Role.entries.filter { it != Role.ADMIN && it != account.role }
                                    .forEach { adminOption(it.name, it.label, false) }
                            }
                        }
                        label {
                            +"所属社团（调整为组织者时填写）"
                            input(type = InputType.text, name = "club") {
                                value = account.club
                                maxLength = "80"
                            }
                        }
                        adminConfirmation(csrfToken, "确认调整身份")
                    }
                }
            }
        }
    }

internal fun HTML.adminActivityPage(
    user: User, row: AdminActivityRow, roster: List<AdminRegistration>, now: LocalDateTime,
    csrfToken: String, flash: String?
) = adminPage(user, AdminSection.ACTIVITIES, row.activity.title, flash) {
    val activity = row.activity
    a(href = "/admin/activities", classes = "back") { +"← 返回活动列表" }
    adminStatusBadge(row.status)
    div("facts") {
        adminFact("主办社团", activity.club)
        adminFact("地点", activity.location)
        adminFact("报名截止", fmtFull(activity.deadline))
        adminFact("活动时间", fmtRange(activity.startAt, activity.endAt))
        adminFact("有效报名 / 名额", "${row.confirmed} / ${activity.capacity}")
        adminFact("审核记录", activity.reviewNote.ifBlank { activity.status.label })
        adminFact("参与要求", activity.requirements.ifBlank { "无特别要求" })
    }
    section("admin-section") {
        h2 { +"活动介绍" }
        activity.description.lineSequence().filter { it.isNotBlank() }.forEach { paragraph -> p { +paragraph } }
    }
    section("admin-section") {
        h2 { +"有效报名名单" }
        if (roster.isEmpty()) empty("暂无有效报名。")
        else div("admin-table-wrap") {
            table("table compact") {
                thead { tr { th { +"姓名" }; th { +"账号" }; th { +"报名时间" } } }
                tbody {
                    roster.forEach {
                        tr { td { +it.name }; td { +it.username }; td { +fmtFull(it.registeredAt) } }
                    }
                }
            }
        }
    }
    if (activity.canAdminCancel(now)) {
        section("danger-zone admin-operation") {
            h2 { +"取消活动" }
            p("muted") { +"活动将停止接受报名，已有的有效报名将一并取消。" }
            form(action = "/admin/activities/${activity.id.encodeURLParameter()}/cancel", method = FormMethod.post) {
                adminConfirmation(csrfToken, "确认取消活动", dangerous = true)
            }
        }
    }
}

private fun FlowContent.adminFact(key: String, value: String) {
    div { h4 { +key }; p { +value } }
}

private fun FORM.adminConfirmation(csrfToken: String, action: String, dangerous: Boolean = false) {
    input(type = InputType.hidden, name = "csrf") { value = csrfToken }
    label {
        +"操作原因"
        textArea(rows = "2") {
            name = "reason"
            maxLength = "200"
            required = true
        }
    }
    label("admin-confirm") {
        input(type = InputType.checkBox, name = "confirmed") {
            value = "yes"
            required = true
        }
        +"我确认执行此操作"
    }
    button(type = ButtonType.submit, classes = if (dangerous) "btn btn-danger" else "btn") { +action }
}

internal fun HTML.adminLogsPage(user: User, logs: List<AdminLog>) =
    adminPage(user, AdminSection.LOGS, "操作记录") {
        if (logs.isEmpty()) empty("暂无管理员操作记录。")
        div("stack") {
            logs.forEach { entry ->
                article("panel admin-log") {
                    val section = if (entry.action == AdminAction.CANCEL_ACTIVITY) "activities" else "users"
                    h3 {
                        +"${entry.action.label} · "
                        a(href = "/admin/$section/${entry.targetId.encodeURLParameter()}") { +entry.targetName }
                    }
                    p("meta") { +"${fmtFull(entry.createdAt)} · ${entry.actor} · ${entry.targetId}" }
                    p { +entry.change }
                    p { +"原因：${entry.reason}" }
                }
            }
        }
    }
