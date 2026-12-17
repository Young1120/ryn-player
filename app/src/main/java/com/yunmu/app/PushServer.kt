package com.yunmu.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 扫码添加订阅的临时局域网推送服务。
 *
 * 安全边界（与「无常驻网页面板」定位一致）：
 * - 仅用户在设置里主动点「扫码添加」时启动，随机端口 + 一次性令牌（URL 参数）；
 * - 5 分钟超时或成功收到一次后自动关闭，不常驻；
 * - 只提供一个表单页，只收订阅名+地址并校验 http/https，不暴露其他任何功能与数据；
 * - 请求体限长，令牌恒定时间比较，响应带 no-store/nosniff。
 */
class PushServer(
    private val onReceived: (name: String, url: String) -> Unit,
    private val onClosed: (reason: String) -> Unit
) {
    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private var thread: Thread? = null

    var url: String = ""
        private set
    val isRunning: Boolean get() = running

    /** 启动服务，成功返回推送页 URL（含令牌），失败返回 null（如无局域网 IP）。 */
    fun start(): String? {
        if (running) return url
        val ip = localIpv4() ?: return null
        val token = ByteArray(9).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        val socket = try {
            ServerSocket(0).apply { soTimeout = 1000 }
        } catch (_: Exception) {
            return null
        }
        serverSocket = socket
        running = true
        url = "http://$ip:${socket.localPort}/?t=$token"
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        thread = Thread {
            var closeReason = "已取消"
            try {
                while (running && System.currentTimeMillis() < deadline) {
                    val client = try {
                        socket.accept()
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }
                    val done = runCatching { handle(client, token) }.getOrDefault(false)
                    if (done) {
                        closeReason = "已收到订阅"
                        break
                    }
                }
                if (running && System.currentTimeMillis() >= deadline) {
                    closeReason = "扫码添加已超时关闭"
                }
            } finally {
                val wasRunning = running
                running = false
                runCatching { socket.close() }
                if (wasRunning) onClosed(closeReason)
            }
        }.apply { isDaemon = true; name = "yunmu-push"; start() }
        return url
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { serverSocket?.close() }
        thread?.interrupt()
    }

    /** 处理一个连接；返回 true 表示已成功收到订阅，服务应关闭。 */
    private fun handle(client: Socket, token: String): Boolean {
        client.use { sock ->
            sock.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return false
            val parts = requestLine.split(" ")
            if (parts.size < 2) return false
            val method = parts[0]
            val path = parts[1]
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            val query = path.substringAfter("?", "")
            val givenToken = query.split("&").firstOrNull { it.startsWith("t=") }
                ?.removePrefix("t=") ?: ""
            val tokenOk = MessageDigest.isEqual(
                givenToken.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8)
            )
            val out = sock.getOutputStream()
            fun respond(code: Int, body: String) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                val head = "HTTP/1.1 $code OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
                    "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.write(bytes)
                out.flush()
            }
            if (!tokenOk) {
                respond(403, page("链接已失效", "请回到电视/手机设置里重新点「扫码添加」。"))
                return false
            }
            return when {
                method == "GET" && (path == "/" || path.startsWith("/?")) -> {
                    respond(200, formPage(token, error = null))
                    false
                }
                method == "POST" && path.startsWith("/add") -> {
                    if (contentLength !in 1..8192) {
                        respond(400, formPage(token, "内容太长，请检查订阅地址。"))
                        return false
                    }
                    val buf = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(buf, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    val fields = String(buf, 0, read).split("&").mapNotNull {
                        val kv = it.split("=", limit = 2)
                        if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
                    }.toMap()
                    val name = fields["name"]?.trim().orEmpty()
                    val subUrl = fields["url"]?.trim().orEmpty()
                    if (!(subUrl.startsWith("http://") || subUrl.startsWith("https://")) ||
                        subUrl.length > 2048
                    ) {
                        respond(400, formPage(token, "订阅地址需以 http:// 或 https:// 开头。"))
                        false
                    } else {
                        respond(200, page("已发送", "订阅已推送到云幕直播，可以关掉这个页面了。"))
                        onReceived(name, subUrl)
                        true
                    }
                }
                else -> {
                    respond(404, page("不存在", "这个页面不存在。"))
                    false
                }
            }
        }
    }

    private fun localIpv4(): String? {
        val candidates = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    // 私有网段 + CGNAT(100.64/10) 等家庭/局域网地址；
                    // isSiteLocalAddress 不覆盖 CGNAT，手动判定
                    if (addr is Inet4Address && !addr.isLoopbackAddress &&
                        !addr.isLinkLocalAddress && isPrivateIpv4(addr.address)
                    ) {
                        candidates += addr.hostAddress ?: continue
                    }
                }
            }
        }
        // 优先常见家庭网段
        return candidates.firstOrNull { it.startsWith("192.168.") }
            ?: candidates.firstOrNull { it.startsWith("10.") }
            ?: candidates.firstOrNull()
    }

    private fun isPrivateIpv4(b: ByteArray): Boolean {
        if (b.size != 4) return false
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        return a == 10 || a == 192 && c == 168 ||
            a == 172 && c in 16..31 ||
            a == 100 && c in 64..127 ||
            a == 198 && c in 18..19 // 基准测试网段，个别网络环境下作为兜底
    }

    private fun page(title: String, message: String): String = """
        <!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>云幕直播 · $title</title><style>
        body{font-family:sans-serif;background:#FFF6EC;color:#3A2A20;margin:0;padding:32px 20px}
        .card{max-width:480px;margin:0 auto;background:#fff;border-radius:20px;padding:28px;
        box-shadow:0 4px 24px rgba(194,65,12,.12)}
        h1{font-size:22px;margin:0 0 12px} p{line-height:1.6;color:#7A6252}
        </style></head><body><div class="card"><h1>$title</h1><p>$message</p></div></body></html>
    """.trimIndent()

    private fun formPage(token: String, error: String?): String = """
        <!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>云幕直播 · 添加订阅</title><style>
        body{font-family:sans-serif;background:#FFF6EC;color:#3A2A20;margin:0;padding:32px 20px}
        .card{max-width:480px;margin:0 auto;background:#fff;border-radius:20px;padding:28px;
        box-shadow:0 4px 24px rgba(194,65,12,.12)}
        h1{font-size:22px;margin:0 0 6px} .sub{color:#7A6252;line-height:1.6;margin:0 0 18px}
        label{display:block;font-size:14px;color:#7A6252;margin:14px 0 6px}
        input{width:100%;box-sizing:border-box;padding:13px 14px;font-size:16px;
        border:1.5px solid #E8C7AC;border-radius:12px;background:#FFFBF5;color:#3A2A20}
        button{width:100%;margin-top:22px;padding:15px;font-size:17px;font-weight:bold;
        border:0;border-radius:14px;background:#F97316;color:#fff}
        .err{color:#DC2626;background:#FEF2F2;border-radius:10px;padding:10px 14px}
        </style></head><body><div class="card">
        <h1>添加订阅到云幕直播</h1>
        <p class="sub">把你的 M3U/TXT 订阅地址粘贴进来，点发送即可。这个页面 5 分钟后自动失效。</p>
        ${if (error != null) "<p class=\"err\">$error</p>" else ""}
        <form method="post" action="/add?t=$token">
        <label>订阅名称（可不填）</label>
        <input name="name" maxlength="50" placeholder="例如：我的订阅">
        <label>订阅地址</label>
        <input name="url" required maxlength="2048" inputmode="url"
               placeholder="https://example.com/iptv.m3u">
        <button type="submit">发送到云幕直播</button>
        </form></div></body></html>
    """.trimIndent()

    companion object {
        const val TIMEOUT_MS = 5 * 60_000L
    }
}
