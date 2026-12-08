package club.web

import club.data.Avatars
import club.data.AdminPasswords
import club.data.Csv
import club.data.MAX_AVATAR_BYTES
import club.data.Store
import club.model.Activity
import club.model.ActivityStatus
import club.model.RegistrationStatus
import club.model.Role
import club.model.User
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.encodeURLParameter
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.origin
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.readBuffer
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

/** 从 cookie 里取出当前登录用户；没登录返回 null。 */
fun ApplicationCall.currentUser(store: Store): User? {
    val token = request.cookies[SESSION_COOKIE]
    val session = Sessions.get(token) ?: return null
    val user = store.user(session.userId)
    if (user != null && user.enabled && user.sessionVersion == session.version) return user
    Sessions.destroy(token)
    return null
}

private suspend fun ApplicationCall.allowOrganizer(user: User): Boolean {
    if (user.role == Role.ORGANIZER) return true
    respondHtml(HttpStatusCode.Forbidden) { errorPage(user, 403, "只有社团组织者可以管理活动。") }
    return false
}

/** 站内跳转并带上一条提示信息。 */
suspend fun ApplicationCall.redirect(path: String, message: String? = null) {
    val target = if (message.isNullOrBlank()) path
    else path + (if (path.contains('?')) "&" else "?") + "msg=" + message.encodeURLParameter()
    respondRedirect(target)
}

fun ApplicationCall.flash(): String? = request.queryParameters["msg"]

/** 二维码里放的完整地址：用浏览器访问时的 Host 头，手机同网段扫码就能打开。 */
fun ApplicationCall.baseUrl(): String = "http://" + (request.headers["Host"] ?: "localhost:8080")

private fun String?.toTime(): LocalDateTime? = try {
    this?.takeIf { it.isNotBlank() }?.let { LocalDateTime.parse(it.trim()) }
} catch (e: Exception) {
    null
}

private suspend fun ApplicationCall.receiveAvatar(): ByteArray? {
    if (!request.contentType().match(ContentType.MultiPart.FormData)) return null
    val limit = MAX_AVATAR_BYTES.toLong() + 1
    return try {
        val part = receiveMultipart(formFieldLimit = limit).readPart()
        try {
            if (part is PartData.FileItem && part.name == "avatar") {
                part.provider().readBuffer(limit).readByteArray()
            } else null
        } finally {
            part?.release()
        }
    } catch (_: BadRequestException) {
        null
    } catch (_: IOException) {
        null
    }
}

fun Application.configureRouting(store: Store) {
    val avatars = Avatars(store.dir.resolve("avatars"))
    routing {
        adminRoutes(store)

        get("/") {
            call.respondRedirect("/activities")
        }

        // ---------------- 公开：活动列表 ----------------

        get("/activities") {
            val q = call.request.queryParameters["q"].orEmpty().trim()
            val now = LocalDateTime.now()
            val list = store.activities
                .filter { it.status == ActivityStatus.PUBLISHED }
                .filter {
                    q.isBlank() || listOf(it.title, it.club, it.location, it.description)
                        .any { text -> text.contains(q, ignoreCase = true) }
                }
                .sortedWith(compareBy({ it.startAt }, { it.id }))
                .map { ActivityView(it, store.confirmedCount(it.id)) }

            call.respondHtml { activitiesPage(call.currentUser(store), list, q, call.flash()) }
        }

        // ---------------- 活动详情 ----------------

        get("/activities/{id}") {
            val id = call.parameters["id"].orEmpty()
            val activity = store.activity(id)
            val user = call.currentUser(store)
            val isStaff = user?.role == Role.TEACHER ||
                (user?.role == Role.ORGANIZER && user.id == activity?.organizerId)

            if (activity == null || (activity.status != ActivityStatus.PUBLISHED && !isStaff)) {
                call.respondHtml(HttpStatusCode.NotFound) {
                    errorPage(user, 404, "这个活动不存在，或者还没有发布。")
                }
                return@get
            }

            call.respondHtml {
                detailPage(
                    user,
                    DetailView(activity, store.confirmedCount(activity.id), store.registrationOf(activity.id, user?.id.orEmpty()), LocalDateTime.now()),
                    call.baseUrl(),
                    call.flash()
                )
            }
        }

        // ---------------- 报名 / 取消 ----------------

        post("/activities/{id}/register") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/activities/" + call.parameters["id"].orEmpty())
                return@post
            }
            val id = call.parameters["id"].orEmpty()
            val error = store.register(id, user.id)
            if (error == null) {
                call.redirect("/activities/$id", "报名成功，活动开始前记得来参加。")
            } else {
                call.redirect("/activities/$id", error)
            }
        }

        post("/registrations/{id}/cancel") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login")
                return@post
            }
            val error = store.cancelRegistration(call.parameters["id"].orEmpty(), user.id)
            if (error == null) call.redirect("/my", "已取消报名。") else call.redirect("/my", error)
        }

        // ---------------- 登录 / 退出 ----------------

        get("/login") {
            if (call.currentUser(store) != null) {
                call.redirect("/activities")
                return@get
            }
            val next = call.request.queryParameters["next"].orEmpty()
            call.respondHtml { loginPage(next, null) }
        }

        post("/login") {
            val form = call.receiveParameters()
            val username = form["username"].orEmpty().trim()
            val password = form["password"].orEmpty()
            val next = form["next"].orEmpty()
            val user = store.userByUsername(username)

            val valid = when (user?.role) {
                Role.ADMIN -> AdminPasswords.matches(password, user.password)
                else -> user?.password == password
            }
            if (user == null || !valid) {
                call.respondHtml { loginPage(next, "用户名或密码不正确。") }
                return@post
            }
            if (!user.enabled) {
                call.respondHtml { loginPage(next, "该账号已停用，请联系管理员。") }
                return@post
            }

            val token = Sessions.create(user.id, user.sessionVersion)
            call.response.cookies.append(
                Cookie(
                    name = SESSION_COOKIE,
                    value = token,
                    path = "/",
                    httpOnly = true,
                    extensions = mapOf("SameSite" to "Lax")
                )
            )
            val destination = next.ifBlank { if (user.role == Role.ADMIN) "/admin" else "/activities" }
            call.redirect(destination, "欢迎回来，${user.name}。")
        }

        post("/logout") {
            Sessions.destroy(call.request.cookies[SESSION_COOKIE])
            call.response.cookies.append(
                Cookie(name = SESSION_COOKIE, value = "", path = "/", maxAge = 0)
            )
            call.redirect("/activities", "已退出登录。")
        }

        // ---------------- 注册 ----------------

        get("/register") {
            if (call.currentUser(store) != null) {
                call.redirect("/activities")
                return@get
            }
            val next = call.request.queryParameters["next"].orEmpty()
            call.respondHtml { registerPage(RegisterForm(next = next), null) }
        }

        post("/register") {
            val form = call.receiveParameters()
            val data = RegisterForm(
                name = form["name"].orEmpty().trim(),
                username = form["username"].orEmpty().trim(),
                password = form["password"].orEmpty(),
                confirm = form["confirm"].orEmpty(),
                role = form["role"].orEmpty().ifBlank { "STUDENT" },
                club = form["club"].orEmpty().trim(),
                next = form["next"].orEmpty().ifBlank { "/activities" }
            )
            val role = if (data.role == "ORGANIZER") Role.ORGANIZER else Role.STUDENT

            val error = when {
                data.name.isBlank() -> "请填写姓名。"
                data.name.length > 20 -> "姓名最多 20 个字。"
                !Regex("^[A-Za-z0-9_]{3,20}$").matches(data.username) ->
                    "用户名需为 3–20 位字母、数字或下划线。"
                store.userByUsername(data.username) != null -> "这个用户名已经被注册了。"
                data.password.length < 6 -> "密码至少 6 位。"
                data.password != data.confirm -> "两次输入的密码不一致。"
                role == Role.ORGANIZER && data.club.isBlank() -> "注册组织者需要填写社团名称。"
                else -> null
            }

            if (error != null) {
                call.respondHtml(HttpStatusCode.BadRequest) { registerPage(data, error) }
                return@post
            }

            val user = store.createUser(
                data.name, data.username, data.password, role,
                if (role == Role.ORGANIZER) data.club else ""
            )
            if (user == null) {
                call.respondHtml(HttpStatusCode.BadRequest) {
                    registerPage(data, "这个用户名已经被注册了。")
                }
                return@post
            }

            val token = Sessions.create(user.id, user.sessionVersion)
            call.response.cookies.append(
                Cookie(
                    name = SESSION_COOKIE,
                    value = token,
                    path = "/",
                    httpOnly = true,
                    extensions = mapOf("SameSite" to "Lax")
                )
            )
            call.redirect(data.next, "注册成功，欢迎你，${user.name}。")
        }

        // ---------------- 个人资料 ----------------

        get("/profile") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/profile")
                return@get
            }
            val hasAvatar = withContext(Dispatchers.IO) { avatars.exists(user.id) }
            call.response.headers.append(HttpHeaders.CacheControl, "private, no-store")
            call.respondHtml { profilePage(user, hasAvatar, call.flash()) }
        }

        get("/profile/avatar") {
            call.response.headers.append(HttpHeaders.CacheControl, "private, no-store")
            val user = call.currentUser(store)
            if (user == null) {
                call.respond(HttpStatusCode.Unauthorized)
                return@get
            }
            val avatar = withContext(Dispatchers.IO) { avatars.read(user.id) }
            if (avatar == null) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.respondBytes(avatar, ContentType.Image.PNG)
        }

        post("/profile/avatar") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/profile")
                return@post
            }
            val bytes = call.receiveAvatar()
            val message = when {
                bytes == null || bytes.isEmpty() -> "请选择 JPG 或 PNG 图片，文件不能超过 8 MB。"
                bytes.size > MAX_AVATAR_BYTES -> "图片不能超过 8 MB。"
                withContext(Dispatchers.IO) { avatars.save(user.id, bytes) } -> "头像已更新。"
                else -> "无法读取这张图片，请选择另一张 JPG 或 PNG。"
            }
            call.redirect("/profile", message)
        }

        // ---------------- 我的报名 ----------------

        get("/my") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/my")
                return@get
            }
            val items = store.registrationsOf(user.id).map { MyItem(it, store.activity(it.activityId)) }
            call.respondHtml { myPage(user, items, call.flash()) }
        }

        // ---------------- 组织者 ----------------

        get("/organizer") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/organizer")
                return@get
            }
            if (user.role != Role.ORGANIZER) {
                call.respondHtml(HttpStatusCode.Forbidden) { errorPage(user, 403, "只有社团组织者可以进入工作台。") }
                return@get
            }
            val items = store.activitiesOf(user.id)
                .sortedByDescending { it.createdAt }
                .map { ActivityView(it, store.confirmedCount(it.id)) }
            call.respondHtml { organizerPage(user, items, call.flash()) }
        }

        get("/organizer/new") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/organizer/new")
                return@get
            }
            if (!call.allowOrganizer(user)) return@get
            call.respondHtml { newActivityPage(user, ActivityForm(club = user.club), null) }
        }

        post("/organizer/new") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/organizer/new")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val form = call.receiveParameters()
            val data = ActivityForm(
                title = form["title"].orEmpty().trim(),
                club = form["club"].orEmpty().trim(),
                location = form["location"].orEmpty().trim(),
                capacity = form["capacity"].orEmpty().trim(),
                deadline = form["deadline"].orEmpty().trim(),
                startAt = form["startAt"].orEmpty().trim(),
                endAt = form["endAt"].orEmpty().trim(),
                requirements = form["requirements"].orEmpty().trim(),
                description = form["description"].orEmpty().trim()
            )
            val capacity = data.capacity.toIntOrNull()
            val deadline = data.deadline.toTime()
            val startAt = data.startAt.toTime()
            val endAt = data.endAt.toTime()

            val error = when {
                data.title.isBlank() -> "活动名称不能为空。"
                data.club.isBlank() -> "主办社团不能为空。"
                data.location.isBlank() -> "活动地点不能为空。"
                capacity == null || capacity < 1 -> "人数上限必须是大于 0 的整数。"
                deadline == null || startAt == null || endAt == null -> "时间格式不正确，请重新选择。"
                !deadline.isBefore(startAt) -> "报名截止时间必须早于活动开始时间。"
                !startAt.isBefore(endAt) -> "活动结束时间必须晚于开始时间。"
                data.description.isBlank() -> "活动介绍不能为空。"
                else -> null
            }

            if (error != null) {
                call.respondHtml(HttpStatusCode.BadRequest) { newActivityPage(user, data, error) }
                return@post
            }

            val created = store.createActivity(
                Activity(
                    id = "", title = data.title, club = data.club, description = data.description,
                    location = data.location, requirements = data.requirements, capacity = capacity!!,
                    deadline = deadline!!, startAt = startAt!!, endAt = endAt!!,
                    organizerId = user.id, status = ActivityStatus.DRAFT, createdAt = LocalDateTime.now()
                )
            )
            call.redirect("/organizer/${created.id}", "活动已保存为草稿，确认后提交审核。")
        }

        get("/organizer/{id}") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/organizer")
                return@get
            }
            val activity = store.activity(call.parameters["id"].orEmpty())
            if (activity == null) {
                call.respondHtml(HttpStatusCode.NotFound) { errorPage(user, 404, "活动不存在。") }
                return@get
            }
            if (user.role != Role.TEACHER && (user.role != Role.ORGANIZER || activity.organizerId != user.id)) {
                call.respondHtml(HttpStatusCode.Forbidden) { errorPage(user, 403, "只能管理自己社团的活动。") }
                return@get
            }
            val roster = store.confirmedRegistrations(activity.id).mapNotNull { r ->
                store.user(r.userId)?.let { RosterRow(r, it) }
            }
            call.respondHtml {
                managePage(user, activity, roster, roster.size, LocalDateTime.now(), call.baseUrl(), call.flash())
            }
        }

        post("/organizer/{id}/submit") {
            val user = call.currentUser(store) ?: run {
                call.redirect("/login")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val error = store.submitForReview(call.parameters["id"].orEmpty(), user.id)
            call.redirect("/organizer/" + call.parameters["id"].orEmpty(), error ?: "已提交审核，等待教师处理。")
        }

        post("/organizer/{id}/deadline") {
            val user = call.currentUser(store) ?: run {
                call.redirect("/login")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val form = call.receiveParameters()
            val deadline = form["deadline"].toTime()
            val error = if (deadline == null) "时间格式不正确。"
            else store.extendDeadline(call.parameters["id"].orEmpty(), user.id, deadline)
            call.redirect("/organizer/" + call.parameters["id"].orEmpty(), error ?: "报名截止时间已更新。")
        }

        post("/organizer/{id}/capacity") {
            val user = call.currentUser(store) ?: run {
                call.redirect("/login")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val capacity = call.receiveParameters()["capacity"]?.toIntOrNull()
            val error = if (capacity == null) "人数上限必须是整数。"
            else store.changeCapacity(call.parameters["id"].orEmpty(), user.id, capacity)
            call.redirect("/organizer/" + call.parameters["id"].orEmpty(), error ?: "人数上限已更新。")
        }

        post("/organizer/{id}/location") {
            val user = call.currentUser(store) ?: run {
                call.redirect("/login")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val location = call.receiveParameters()["location"].orEmpty()
            val error = store.changeLocation(call.parameters["id"].orEmpty(), user.id, location)
            call.redirect("/organizer/" + call.parameters["id"].orEmpty(), error ?: "活动地点已更新。")
        }

        post("/organizer/{id}/cancel") {
            val user = call.currentUser(store) ?: run {
                call.redirect("/login")
                return@post
            }
            if (!call.allowOrganizer(user)) return@post
            val error = store.cancelActivity(call.parameters["id"].orEmpty(), user.id)
            call.redirect("/organizer", error ?: "活动已取消。")
        }

        get("/organizer/{id}/roster.csv") {
            val user = call.currentUser(store)
            if (user == null) {
                call.respond(HttpStatusCode.Unauthorized)
                return@get
            }
            val activity = store.activity(call.parameters["id"].orEmpty())
            if (activity == null || user.role != Role.ORGANIZER || activity.organizerId != user.id) {
                call.respond(HttpStatusCode.Forbidden)
                return@get
            }
            val rows = store.confirmedRegistrations(activity.id).mapNotNull { r ->
                store.user(r.userId)?.let { u -> listOf(r.id, u.name, u.username, Store.fmt(r.createdAt)) }
            }
            val csv = buildString {
                appendLine(Csv.encodeLine(listOf("报名编号", "姓名", "账号", "报名时间")))
                rows.forEach { appendLine(Csv.encodeLine(it)) }
            }
            call.response.headers.append(
                "Content-Disposition",
                "attachment; filename=\"roster-${activity.id}.csv\""
            )
            call.respondText(csv, ContentType("text", "csv").withCharset(Charsets.UTF_8))
        }

        // ---------------- 教师审核 ----------------

        get("/teacher") {
            val user = call.currentUser(store)
            if (user == null) {
                call.redirect("/login?next=/teacher")
                return@get
            }
            if (user.role != Role.TEACHER) {
                call.respondHtml(HttpStatusCode.Forbidden) { errorPage(user, 403, "只有社团管理教师可以审核活动。") }
                return@get
            }
            val pending = store.pendingActivities()
                .sortedBy { it.createdAt }
                .map { ActivityView(it, store.confirmedCount(it.id)) }
            call.respondHtml { teacherPage(user, pending, call.flash()) }
        }

        post("/teacher/{id}/approve") {
            val user = call.currentUser(store)
            if (user?.role != Role.TEACHER) {
                call.respond(HttpStatusCode.Forbidden)
                return@post
            }
            val error = store.approve(call.parameters["id"].orEmpty())
            call.redirect("/teacher", error ?: "已通过审核，活动现已发布。")
        }

        post("/teacher/{id}/reject") {
            val user = call.currentUser(store)
            if (user?.role != Role.TEACHER) {
                call.respond(HttpStatusCode.Forbidden)
                return@post
            }
            val reason = call.receiveParameters()["reason"].orEmpty()
            val error = store.reject(call.parameters["id"].orEmpty(), reason)
            call.redirect("/teacher", error ?: "已驳回，并记录了驳回原因。")
        }

        // ---------------- 二维码 ----------------

        get("/qr/{id}") {
            val id = call.parameters["id"].orEmpty().removeSuffix(".png")
            val activity = store.activity(id)
            if (activity == null) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            val png = Qr.png(call.baseUrl() + "/activities/" + activity.id)
            call.respondBytes(png, ContentType.Image.PNG)
        }
    }
}
