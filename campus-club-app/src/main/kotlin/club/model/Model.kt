package club.model

import java.time.LocalDateTime

/** 系统里的用户角色。 */
enum class Role(val label: String) {
    STUDENT("学生"),
    ORGANIZER("社团组织者"),
    TEACHER("社团管理教师"),
    ADMIN("管理员")
}

/** 登录用户。管理员密码存为哈希，兼容已有演示账号。 */
data class User(
    val id: String,
    val name: String,
    val username: String,
    val password: String,
    val role: Role,
    val club: String = "",
    val enabled: Boolean = true,
    val sessionVersion: Long = 0
)

/** 活动状态机：DRAFT -> PENDING -> PUBLISHED / REJECTED；PUBLISHED -> CANCELLED / FINISHED。 */
enum class ActivityStatus(val label: String) {
    DRAFT("草稿"),
    PENDING("待审核"),
    PUBLISHED("已发布"),
    REJECTED("已驳回"),
    CANCELLED("已取消"),
    FINISHED("已结束")
}

data class Activity(
    val id: String,
    val title: String,
    val club: String,
    val description: String,
    val location: String,
    val requirements: String,
    val capacity: Int,
    val deadline: LocalDateTime,
    val startAt: LocalDateTime,
    val endAt: LocalDateTime,
    val organizerId: String,
    val status: ActivityStatus,
    val reviewNote: String = "",
    val createdAt: LocalDateTime
) {
    /** 已发布但活动时间已过的，对外显示为「已结束」。 */
    fun effectiveStatus(now: LocalDateTime): ActivityStatus =
        if (status == ActivityStatus.PUBLISHED && now.isAfter(endAt)) ActivityStatus.FINISHED else status
}

enum class RegistrationStatus(val label: String) {
    CONFIRMED("已报名"),
    CANCELLED("已取消")
}

data class Registration(
    val id: String,
    val activityId: String,
    val userId: String,
    val status: RegistrationStatus,
    val createdAt: LocalDateTime
)
