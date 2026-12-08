package club.web

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 极简会话表：token -> 用户 id，保存在内存里。
 *
 * 教学版故意写成"看得见"的形式；重启服务后所有人都要重新登录。
 * 正式项目应改用 Ktor 的 Sessions 插件 + 数据库/Redis 存储。
 */
object Sessions {
    data class Session(val userId: String, val version: Long, val csrfToken: String)

    private val tokens = ConcurrentHashMap<String, Session>()

    fun create(userId: String, version: Long): String {
        val token = UUID.randomUUID().toString().replace("-", "")
        tokens[token] = Session(userId, version, UUID.randomUUID().toString())
        return token
    }

    fun get(token: String?): Session? = token?.let { tokens[it] }

    fun destroy(token: String?) {
        if (token != null) tokens.remove(token)
    }
}

const val SESSION_COOKIE = "sid"
