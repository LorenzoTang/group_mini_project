package club.web

import club.model.Activity
import club.model.ActivityStatus
import club.model.Registration
import club.model.RegistrationStatus
import club.model.Role
import club.model.User
import kotlinx.html.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private val FULL_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val INPUT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

fun fmtCn(t: LocalDateTime): String = t.format(DATE_FORMAT)
fun fmtFull(t: LocalDateTime): String = t.format(FULL_FORMAT)
fun fmtInput(t: LocalDateTime?): String = t?.format(INPUT_FORMAT) ?: ""

/** 同一天显示成「10月24日 14:00 – 17:00」，跨天则两端都写全。 */
fun fmtRange(start: LocalDateTime, end: LocalDateTime): String =
    if (start.toLocalDate() == end.toLocalDate()) {
        fmtCn(start) + " – " + end.format(TIME_FORMAT)
    } else {
        fmtCn(start) + " – " + fmtCn(end)
    }

private enum class Destination(val id: String, val url: String, val label: String) {
    ACTIVITIES("activities", "/activities", "活动"),
    MY("my", "/my", "我的报名"),
    ORGANIZER("organizer", "/organizer", "组织者"),
    TEACHER("teacher", "/teacher", "审核"),
    ADMIN("admin", "/admin", "管理"),
    PROFILE("profile", "/profile", "我的")
}

private fun NAV.destinationLink(destination: Destination, active: String, showIcon: Boolean = false) {
    a(href = destination.url) {
        if (destination.id == active) attributes["aria-current"] = "page"
        if (showIcon) {
            span(classes = "bottom-nav-icon ${destination.id}") {
                attributes["aria-hidden"] = "true"
            }
        }
        +destination.label
    }
}

/** 所有页面共用的外壳。 */
fun HTML.page(user: User?, title: String, active: String = "", flash: String? = null, block: FlowContent.() -> Unit) {
    val destinations = buildList {
        add(Destination.ACTIVITIES)
        if (user != null) add(Destination.MY)
        if (user?.role == Role.ORGANIZER) add(Destination.ORGANIZER)
        if (user?.role == Role.TEACHER) add(Destination.TEACHER)
        if (user?.role == Role.ADMIN) add(Destination.ADMIN)
        if (user != null) add(Destination.PROFILE)
    }
    head {
        meta { charset = "utf-8" }
        meta { name = "viewport"; content = "width=device-width, initial-scale=1" }
        title { +"$title · 校园社团活动" }
        link(rel = "stylesheet", href = "/static/style.css")
    }
    body(classes = if (user != null) "has-bottom-nav" else null) {
        header("topbar") {
            div("topbar-inner") {
                a(href = "/activities", classes = "brand") { +"校园社团活动" }
                nav("desktop-nav") {
                    attributes["aria-label"] = "主要功能"
                    destinations.forEach { destinationLink(it, active) }
                }
                if (user == null) {
                    a(href = "/login", classes = "btn btn-ghost") { +"登录" }
                } else {
                    div("userchip") {
                        span("who") { +user.name }
                        span("role") { +user.role.label }
                        form(action = "/logout", method = FormMethod.post) {
                            button(type = ButtonType.submit, classes = "link") { +"退出" }
                        }
                    }
                }
            }
        }
        main("container") {
            flash?.let { message -> div(classes = "flash") { +message } }
            block.invoke(this)
        }
        footer("footer") {
            +"COMP2850 Mini Project · Group 2"
        }
        if (user != null) {
            nav("bottom-nav") {
                attributes["aria-label"] = "主要功能"
                destinations.forEach { destinationLink(it, active, showIcon = true) }
            }
        }
    }
}

fun HTML.profilePage(user: User, hasAvatar: Boolean, flash: String?) = page(
    user, "我的", active = "profile", flash = flash
) {
    section("profile") {
        h1 { +"我的" }
        div("panel profile-panel") {
            div("profile-identity") {
                if (hasAvatar) {
                    img(src = "/profile/avatar", alt = "当前头像", classes = "profile-avatar")
                } else {
                    div("profile-avatar profile-avatar-placeholder") {
                        img(src = "/static/nav/profile.svg", alt = "默认头像")
                    }
                }
                div("profile-person") {
                    span("profile-label") { +"姓名" }
                    h2 { +user.name }
                    p("profile-role") { +"身份 · ${user.role.label}" }
                }
            }
            form(action = "/profile/avatar", method = FormMethod.post, classes = "profile-upload") {
                attributes["enctype"] = "multipart/form-data"
                label {
                    htmlFor = "avatar"
                    +(if (hasAvatar) "更换头像" else "上传头像")
                }
                input(type = InputType.file, name = "avatar") {
                    id = "avatar"
                    required = true
                    attributes["accept"] = "image/jpeg,image/png"
                    attributes["aria-describedby"] = "avatar-form-help"
                }
                p("hint") {
                    id = "avatar-form-help"
                    +"支持 JPG、PNG，最大 8 MB。"
                }
                button(type = ButtonType.submit, classes = "btn") { +"保存头像" }
            }
        }
    }
}

fun FlowContent.badge(status: ActivityStatus) {
    span(classes = "badge s-" + status.name.lowercase()) { +status.label }
}

fun FlowContent.empty(text: String) {
    div(classes = "empty") { +text }
}

// ---------------------------------------------------------------- 活动列表

data class ActivityView(val activity: Activity, val confirmed: Int)

fun HTML.activitiesPage(user: User?, list: List<ActivityView>, q: String, flash: String?) = page(
    user, "活动列表", active = "activities", flash = flash
) {
    section("hero") {
        h1 { +"发现校园活动" }
        p(classes = "lede") { +"浏览社团发布的活动，扫码或点进详情即可报名。" }
        form(action = "/activities", method = FormMethod.get, classes = "search") {
            input(type = InputType.text, name = "q") {
                value = q
                placeholder = "搜索活动名称、社团或地点"
            }
            button(type = ButtonType.submit, classes = "btn") { +"搜索" }
        }
    }

    div(classes = "list-head") {
        h2 { +"当前活动" }
        span(classes = "count") { +"${list.size} 个" }
    }

    if (list.isEmpty()) {
        empty("没有找到匹配的活动，换个关键词试试。")
    } else {
        div(classes = "grid") {
            list.forEach { view ->
                val a = view.activity
                a(href = "/activities/${a.id}", classes = "card activity-card") {
                    div(classes = "card-top") {
                        span(classes = "club") { +a.club }
                        badge(a.effectiveStatus(LocalDateTime.now()))
                    }
                    h3 { +a.title }
                    p(classes = "meta") { +"${fmtCn(a.startAt)} · ${a.location}" }
                    div(classes = "card-foot") {
                        span { +"已报名 ${view.confirmed}/${a.capacity}" }
                        span { +"截止 ${fmtCn(a.deadline)}" }
                    }
                }
            }
        }
        script(src = "/static/activity-cards.js") { defer = true }
    }
}

// ---------------------------------------------------------------- 活动详情

data class DetailView(
    val activity: Activity,
    val confirmed: Int,
    val myRegistration: Registration?,
    val now: LocalDateTime
)

fun HTML.detailPage(user: User?, v: DetailView, baseUrl: String, flash: String?) = page(
    user, v.activity.title, active = "activities", flash = flash
) {
    val a = v.activity
    val status = a.effectiveStatus(v.now)
    val isOwner = user != null && user.id == a.organizerId
    val registered = v.myRegistration?.status == RegistrationStatus.CONFIRMED

    a(href = "/activities", classes = "back") { +"← 返回活动列表" }

    article("detail") {
        div(classes = "detail-main") {
            div(classes = "detail-head") {
                h1 { +a.title }
                badge(status)
            }
            p(classes = "lede") {
                +a.club
                +" · "
                +a.location
            }

            div(classes = "facts") {
                div { h4 { +"活动时间" }; p { +fmtRange(a.startAt, a.endAt) } }
                div { h4 { +"报名截止" }; p { +fmtFull(a.deadline) } }
                div { h4 { +"名额" }; p { +"${v.confirmed} / ${a.capacity} 人" } }
                div { h4 { +"参与要求" }; p { +a.requirements.ifBlank { "无特别要求" } } }
            }

            h2 { +"活动介绍" }
            a.description.split("\n").filter { it.isNotBlank() }.forEach { paragraph -> p { +paragraph } }

            if (status == ActivityStatus.REJECTED && a.reviewNote.isNotBlank()) {
                div(classes = "notice warn") { +"审核未通过：${a.reviewNote}" }
            }
        }

        aside(classes = "detail-side") {
            div(classes = "panel") {
                h3 { +"报名" }
                when {
                    status == ActivityStatus.FINISHED -> p(classes = "muted") { +"活动已结束" }
                    status == ActivityStatus.CANCELLED -> p(classes = "muted") { +"活动已被组织者取消" }
                    status != ActivityStatus.PUBLISHED -> p(classes = "muted") { +"活动尚未发布" }
                    v.now.isAfter(a.deadline) -> p(classes = "muted") { +"报名已截止" }
                    user == null -> a(href = "/login?next=/activities/${a.id}", classes = "btn btn-block") { +"登录后报名" }
                    registered -> {
                        div(classes = "okline") { +"✓ 你已报名" }
                        form(action = "/registrations/${v.myRegistration?.id}/cancel", method = FormMethod.post) {
                            button(type = ButtonType.submit, classes = "btn btn-ghost btn-block") { +"取消报名" }
                        }
                    }
                    v.confirmed >= a.capacity -> p(classes = "muted") { +"名额已满" }
                    else -> form(action = "/activities/${a.id}/register", method = FormMethod.post) {
                        button(type = ButtonType.submit, classes = "btn btn-block") { +"立即报名" }
                    }
                }
                p(classes = "hint") { +"报名成功后可在「我的报名」查看并设置提醒。" }

                if (isOwner) {
                    div(classes = "divider")
                    a(href = "/organizer/${a.id}", classes = "btn btn-ghost btn-block") { +"管理这个活动" }
                }
            }

            if (status == ActivityStatus.PUBLISHED) {
                div(classes = "panel qr-panel") {
                    h3 { +"扫码报名" }
                    img(src = "/qr/${a.id}", alt = "活动报名二维码", classes = "qr") {}
                    p(classes = "hint") {
                        +baseUrl
                        +"/activities/"
                        +a.id
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 登录

fun HTML.loginPage(next: String, error: String?) = page(null, "登录") {
    div(classes = "narrow") {
        h1 { +"登录" }
        p(classes = "lede") { +"样板内置了三个演示账号，密码都是 123456。" }
        if (error != null) div(classes = "notice warn") { +error }
        form(action = "/login", method = FormMethod.post, classes = "card form") {
            input(type = InputType.hidden, name = "next") { value = next }
            label { +"用户名" }
            input(type = InputType.text, name = "username") {
                required = true
                placeholder = "student1"
            }
            label { +"密码" }
            input(type = InputType.password, name = "password") {
                required = true
            }
            button(type = ButtonType.submit, classes = "btn btn-block") { +"登录" }
        }
        p(classes = "hint") {
            +"还没有账号？"
            a(href = "/register") { +"去注册" }
        }
        div(classes = "panel") {
            h3 { +"演示账号" }
            ul(classes = "plain") {
                li { code { +"student1" }; +" / 123456 — 学生（可报名）" }
                li { code { +"organizer1" }; +" / 123456 — 组织者（可发布活动）" }
                li { code { +"teacher1" }; +" / 123456 — 教师（可审核）" }
            }
        }
    }
}

// ---------------------------------------------------------------- 注册

data class RegisterForm(
    val name: String = "",
    val username: String = "",
    val password: String = "",
    val confirm: String = "",
    val role: String = "STUDENT",
    val club: String = "",
    val next: String = "/activities"
)

fun HTML.registerPage(form: RegisterForm, error: String?) = page(null, "注册") {
    div(classes = "narrow") {
        h1 { +"注册" }
        p(classes = "lede") { +"学生和社团组织者可以自助注册；教师账号由学校统一开通。" }
        if (error != null) div(classes = "notice warn") { +error }

        form(action = "/register", method = FormMethod.post, classes = "card form") {
            input(type = InputType.hidden, name = "next") { value = form.next }

            label { +"姓名" }
            input(type = InputType.text, name = "name") {
                value = form.name
                required = true
                placeholder = "例如：张三"
            }

            label { +"用户名（登录用）" }
            input(type = InputType.text, name = "username") {
                value = form.username
                required = true
                placeholder = "3–20 位字母、数字或下划线"
            }

            div(classes = "form-row") {
                div {
                    label { +"密码" }
                    input(type = InputType.password, name = "password") {
                        required = true
                        placeholder = "至少 6 位"
                    }
                }
                div {
                    label { +"确认密码" }
                    input(type = InputType.password, name = "confirm") {
                        required = true
                    }
                }
            }

            label { +"我是" }
            select {
                name = "role"
                option {
                    value = "STUDENT"
                    if (form.role != "ORGANIZER") selected = true
                    +"学生"
                }
                option {
                    value = "ORGANIZER"
                    if (form.role == "ORGANIZER") selected = true
                    +"社团组织者"
                }
            }

            label { +"社团名称（组织者必填）" }
            input(type = InputType.text, name = "club") {
                value = form.club
                placeholder = "例如：摄影协会；学生留空即可"
            }

            button(type = ButtonType.submit, classes = "btn btn-block") { +"注册并登录" }
        }

        p(classes = "hint") {
            +"已经有账号了？"
            a(href = "/login") { +"直接登录" }
        }
    }
}

// ---------------------------------------------------------------- 我的报名

data class MyItem(val registration: Registration, val activity: Activity?)

fun HTML.myPage(user: User, items: List<MyItem>, flash: String?) = page(
    user, "我的报名", active = "my", flash = flash
) {
    h1 { +"我的报名" }
    if (items.isEmpty()) {
        empty("你还没有报名任何活动。")
        a(href = "/activities", classes = "btn") { +"去看看活动" }
    } else {
        div(classes = "stack") {
            items.forEach { item ->
                val a = item.activity
                div(classes = "row-card") {
                    div {
                        if (a != null) {
                            a(href = "/activities/${a.id}", classes = "row-title") { +a.title }
                            p(classes = "meta") { +"${a.club} · ${fmtFull(a.startAt)} · ${a.location}" }
                        } else {
                            p(classes = "row-title") { +"（活动已删除）" }
                        }
                        span(classes = "pill " + item.registration.status.name.lowercase()) {
                            +item.registration.status.label
                        }
                    }
                    if (item.registration.status == RegistrationStatus.CONFIRMED) {
                        form(action = "/registrations/${item.registration.id}/cancel", method = FormMethod.post) {
                            button(type = ButtonType.submit, classes = "btn btn-ghost") { +"取消报名" }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 组织者

fun HTML.organizerPage(user: User, items: List<ActivityView>, flash: String?) = page(
    user, "组织者工作台", active = "organizer", flash = flash
) {
    div(classes = "list-head") {
        h1 { +"组织者工作台" }
        a(href = "/organizer/new", classes = "btn") { +"＋ 发布新活动" }
    }
    p(classes = "lede") { +"${user.club.ifBlank { "我的社团" }} · 共 ${items.size} 个活动" }

    if (items.isEmpty()) {
        empty("还没有发布过活动，点右上角「发布新活动」开始。")
    } else {
        table(classes = "table") {
            thead {
                tr { th { +"活动" }; th { +"状态" }; th { +"报名" }; th { +"截止" }; th { +"操作" } }
            }
            tbody {
                items.forEach { view ->
                    val a = view.activity
                    tr {
                        td {
                            div { strong { +a.title } }
                            div(classes = "meta") { +a.club }
                        }
                        td { badge(a.effectiveStatus(LocalDateTime.now())) }
                        td { +"${view.confirmed}/${a.capacity}" }
                        td { +fmtCn(a.deadline) }
                        td { a(href = "/organizer/${a.id}", classes = "btn btn-sm") { +"管理" } }
                    }
                }
            }
        }
    }
}

data class ActivityForm(
    val title: String = "",
    val club: String = "",
    val location: String = "",
    val capacity: String = "30",
    val deadline: String = "",
    val startAt: String = "",
    val endAt: String = "",
    val requirements: String = "",
    val description: String = ""
)

fun HTML.newActivityPage(user: User, form: ActivityForm, error: String?) = page(
    user, "发布新活动", active = "organizer"
) {
    a(href = "/organizer", classes = "back") { +"← 返回工作台" }
    h1 { +"发布新活动" }
    p(classes = "lede") { +"保存后是「草稿」，确认无误再提交审核，教师通过后才会出现在活动列表。" }
    if (error != null) div(classes = "notice warn") { +error }

    form(action = "/organizer/new", method = FormMethod.post, classes = "card form") {
        label { +"活动名称" }
        input(type = InputType.text, name = "title") {
            value = form.title
            required = true
            placeholder = "例如：秋日校园人像摄影外拍"
        }
        label { +"主办社团" }
        input(type = InputType.text, name = "club") {
            value = form.club.ifBlank { user.club }
            required = true
        }
        label { +"活动地点" }
        input(type = InputType.text, name = "location") {
            value = form.location
            required = true
            placeholder = "例如：犀浦校区 银杏大道"
        }
        div(classes = "form-row") {
            div {
                label { +"人数上限" }
                input(type = InputType.number, name = "capacity") {
                    value = form.capacity
                    min = "1"
                    required = true
                }
            }
            div {
                label { +"报名截止" }
                input(type = InputType.dateTimeLocal, name = "deadline") {
                    value = form.deadline
                    required = true
                }
            }
        }
        div(classes = "form-row") {
            div {
                label { +"活动开始" }
                input(type = InputType.dateTimeLocal, name = "startAt") {
                    value = form.startAt
                    required = true
                }
            }
            div {
                label { +"活动结束" }
                input(type = InputType.dateTimeLocal, name = "endAt") {
                    value = form.endAt
                    required = true
                }
            }
        }
        label { +"参与要求" }
        input(type = InputType.text, name = "requirements") {
            value = form.requirements
            placeholder = "例如：自带相机；穿运动鞋"
        }
        label { +"活动介绍" }
        textArea(rows = "6") {
            name = "description"
            +form.description
        }
        button(type = ButtonType.submit, classes = "btn") { +"保存为草稿" }
    }
}

data class RosterRow(val registration: Registration, val user: User)

fun HTML.managePage(
    user: User,
    activity: Activity,
    roster: List<RosterRow>,
    confirmed: Int,
    now: LocalDateTime,
    baseUrl: String,
    flash: String?
) = page(user, "管理：" + activity.title, active = "organizer", flash = flash) {
    a(href = "/organizer", classes = "back") { +"← 返回工作台" }
    div(classes = "list-head") {
        h1 { +activity.title }
        badge(activity.effectiveStatus(now))
    }
    p(classes = "meta") {
        +activity.club
        +" · "
        +fmtFull(activity.startAt)
        +" · "
        +activity.location
        +" · 报名 ${confirmed}/${activity.capacity}"
    }

    if (activity.status == ActivityStatus.DRAFT || activity.status == ActivityStatus.REJECTED) {
        div(classes = "panel") {
            h3 { +"下一步" }
            if (activity.status == ActivityStatus.REJECTED && activity.reviewNote.isNotBlank()) {
                div(classes = "notice warn") { +"上次审核未通过：${activity.reviewNote}" }
            }
            p(classes = "muted") { +"提交后进入教师审核队列，通过后自动出现在活动列表。" }
            form(action = "/organizer/${activity.id}/submit", method = FormMethod.post) {
                button(type = ButtonType.submit, classes = "btn") { +"提交审核" }
            }
        }
    }

    div(classes = "manage-grid") {
        div(classes = "panel") {
            h3 { +"修改报名截止时间" }
            form(action = "/organizer/${activity.id}/deadline", method = FormMethod.post, classes = "inline-form") {
                input(type = InputType.dateTimeLocal, name = "deadline") {
                    value = fmtInput(activity.deadline)
                    required = true
                }
                button(type = ButtonType.submit, classes = "btn btn-sm") { +"保存" }
            }
            p(classes = "hint") { +"可用于延长报名；不能晚于活动开始时间。" }

            div(classes = "divider")
            h3 { +"修改人数上限" }
            form(action = "/organizer/${activity.id}/capacity", method = FormMethod.post, classes = "inline-form") {
                input(type = InputType.number, name = "capacity") {
                    value = activity.capacity.toString()
                    min = confirmed.toString()
                    required = true
                }
                button(type = ButtonType.submit, classes = "btn btn-sm") { +"保存" }
            }
            p(classes = "hint") { +"只能扩大；不能小于已报名人数（当前 $confirmed 人）。" }

            div(classes = "divider")
            h3 { +"修改活动地点" }
            form(action = "/organizer/${activity.id}/location", method = FormMethod.post, classes = "inline-form") {
                input(type = InputType.text, name = "location") {
                    value = activity.location
                    required = true
                }
                button(type = ButtonType.submit, classes = "btn btn-sm") { +"保存" }
            }
        }

        div(classes = "panel") {
            h3 { +"报名名单（$confirmed 人）" }
            if (roster.isEmpty()) {
                p(classes = "muted") { +"还没有人报名。" }
            } else {
                table(classes = "table compact") {
                    thead { tr { th { +"# " }; th { +"姓名" }; th { +"账号" }; th { +"报名时间" } } }
                    tbody {
                        roster.forEachIndexed { index, row ->
                            tr {
                                td { +(index + 1).toString() }
                                td { +row.user.name }
                                td { +row.user.username }
                                td { +fmtCn(row.registration.createdAt) }
                            }
                        }
                    }
                }
            }
            a(href = "/organizer/${activity.id}/roster.csv", classes = "btn btn-ghost btn-sm") { +"导出 CSV" }
        }
    }

    div(classes = "panel") {
        h3 { +"二维码" }
        div(classes = "qr-row") {
            img(src = "/qr/${activity.id}", alt = "报名二维码", classes = "qr") {}
            div {
                p { +"把这张二维码打印出来贴在展台，学生扫码即可打开报名页。" }
                code {
                    +baseUrl
                    +"/activities/"
                    +activity.id
                }
            }
        }
    }

    div(classes = "danger-zone") {
        form(action = "/organizer/${activity.id}/cancel", method = FormMethod.post) {
            button(type = ButtonType.submit, classes = "btn btn-danger") { +"取消这个活动" }
        }
        p(classes = "hint") { +"取消后活动仍保留在列表里并标注「已取消」，已报名记录不会删除。" }
    }
}

// ---------------------------------------------------------------- 教师审核

fun HTML.teacherPage(user: User, pending: List<ActivityView>, flash: String?) = page(
    user, "活动审核", active = "teacher", flash = flash
) {
    h1 { +"活动审核" }
    p(classes = "lede") { +"所有活动必须经社团管理教师审核后才能发布。当前有 ${pending.size} 个待审核。" }

    if (pending.isEmpty()) {
        empty("暂无待审核的活动。")
    } else {
        div(classes = "stack") {
            pending.forEach { view ->
                val a = view.activity
                div(classes = "row-card review") {
                    div(classes = "review-body") {
                        div(classes = "review-head") {
                            strong { +a.title }
                            badge(a.status)
                        }
                        p(classes = "meta") { +"${a.club} · ${fmtFull(a.startAt)} · ${a.location} · 上限 ${a.capacity} 人" }
                        p { +a.description }
                        p(classes = "meta") { +"要求：${a.requirements.ifBlank { "无" }}" }
                    }
                    div(classes = "review-actions") {
                        form(action = "/teacher/${a.id}/approve", method = FormMethod.post) {
                            button(type = ButtonType.submit, classes = "btn") { +"通过" }
                        }
                        form(action = "/teacher/${a.id}/reject", method = FormMethod.post, classes = "reject-form") {
                            input(type = InputType.text, name = "reason") {
                                placeholder = "驳回原因"
                                required = true
                            }
                            button(type = ButtonType.submit, classes = "btn btn-danger") { +"驳回" }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 错误页

fun HTML.errorPage(user: User?, code: Int, message: String) = page(user, "出错了") {
    div(classes = "narrow center") {
        h1 { +code.toString() }
        p(classes = "lede") { +message }
        a(href = "/activities", classes = "btn") { +"回到活动列表" }
    }
}
