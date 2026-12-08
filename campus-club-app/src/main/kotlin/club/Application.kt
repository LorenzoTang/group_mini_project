package club

import club.data.Store
import club.web.configureRouting
import club.web.errorPage
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticResources
import io.ktor.server.html.respondHtml
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.routing
import java.nio.file.Path

fun main() {
    val port = System.getenv("APP_PORT")?.toIntOrNull() ?: 8080
    val dataDir = Path.of(System.getenv("APP_DATA_DIR") ?: "data")
    val store = Store(dataDir)
    System.getenv("APP_ADMIN_PASSWORD")?.let { password ->
        store.ensureAdmin(System.getenv("APP_ADMIN_USERNAME") ?: "admin", password)
    }

    println("Campus club app started: http://localhost:$port")
    println("Data directory: ${dataDir.toAbsolutePath()}")

    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        module(store)
    }.start(wait = true)
}

fun Application.module(store: Store) {
    install(CallLogging)
    install(DefaultHeaders)

    install(StatusPages) {
        status(HttpStatusCode.NotFound) { call, _ ->
            call.respondHtml(HttpStatusCode.NotFound) { errorPage(null, 404, "这个页面不存在，可能链接输错了。") }
        }
        exception<Throwable> { call, cause ->
            call.application.log.error("请求处理失败", cause)
            call.respondHtml(HttpStatusCode.InternalServerError) {
                errorPage(null, 500, "服务器内部错误，请查看控制台日志定位问题。")
            }
        }
    }

    routing {
        // src/main/resources/static 下的文件映射到 /static 路径
        staticResources("/static", "static")
    }

    configureRouting(store)
}
