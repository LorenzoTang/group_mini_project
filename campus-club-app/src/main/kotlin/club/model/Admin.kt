package club.model

import java.time.LocalDateTime

enum class AdminActivityStatus(val label: String) {
    DRAFT("草稿"),
    PENDING("待审核"),
    REJECTED("已驳回"),
    OPEN("报名中"),
    UPCOMING("待开始"),
    IN_PROGRESS("进行中"),
    FINISHED("已结束"),
    CANCELLED("已取消")
}

fun Activity.adminStatus(now: LocalDateTime): AdminActivityStatus = when (status) {
    ActivityStatus.DRAFT -> AdminActivityStatus.DRAFT
    ActivityStatus.PENDING -> AdminActivityStatus.PENDING
    ActivityStatus.REJECTED -> AdminActivityStatus.REJECTED
    ActivityStatus.CANCELLED -> AdminActivityStatus.CANCELLED
    ActivityStatus.FINISHED -> AdminActivityStatus.FINISHED
    ActivityStatus.PUBLISHED -> when {
        !now.isBefore(endAt) -> AdminActivityStatus.FINISHED
        !now.isBefore(startAt) -> AdminActivityStatus.IN_PROGRESS
        now.isAfter(deadline) -> AdminActivityStatus.UPCOMING
        else -> AdminActivityStatus.OPEN
    }
}

fun Activity.canAdminCancel(now: LocalDateTime): Boolean =
    status == ActivityStatus.PENDING || (status == ActivityStatus.PUBLISHED && now.isBefore(endAt))

data class AdminAccount(
    val id: String,
    val name: String,
    val username: String,
    val role: Role,
    val club: String,
    val enabled: Boolean
)

data class AdminActivity(val activity: Activity, val confirmed: Int)

data class AdminRegistration(val name: String, val username: String, val registeredAt: LocalDateTime)

enum class AdminAction(val label: String) {
    CANCEL_ACTIVITY("取消活动"),
    DISABLE_ACCOUNT("停用账号"),
    ENABLE_ACCOUNT("恢复账号"),
    CHANGE_ROLE("调整身份")
}

data class AdminLog(
    val actor: String,
    val action: AdminAction,
    val targetId: String,
    val targetName: String,
    val change: String,
    val reason: String,
    val createdAt: LocalDateTime
)
