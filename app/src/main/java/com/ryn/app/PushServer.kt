package com.ryn.app

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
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
 * - 只绑局域网 IP（不监听所有网卡），单连接有总截止时间，慢发请求头也占不住服务；
 * - 请求行+请求头限行数/单行长度/总字节，请求体限长，令牌恒定时间比较，
 *   响应带 no-store/nosniff。
 */
class PushServer(
    private val onReceived: (name: String, url: String) -> Unit,
    private val onClosed: (reason: String) -> Unit
) {
    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    // 当前正在处理的连接：取消时一并关闭，避免慢连接拖住服务线程
    @Volatile
    private var clientSocket: Socket? = null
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
            // 只绑选定的局域网 IP，不监听所有网卡（如蜂窝/VPN 接口）
            ServerSocket(0, 50, InetAddress.getByName(ip)).apply { soTimeout = 1000 }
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
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }
                    // 单连接总截止：不超过服务期限，且自身最多占用 CONNECTION_TIMEOUT_MS，
                    // 慢发请求头/请求体无法把单线程服务拖到 5 分钟期限之后
                    val connDeadline = minOf(
                        deadline, System.currentTimeMillis() + CONNECTION_TIMEOUT_MS
                    )
                    clientSocket = client
                    val done = try {
                        runCatching { handle(client, token, connDeadline) }
                            .getOrDefault(false)
                    } finally {
                        if (clientSocket === client) clientSocket = null
                    }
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
        }.apply { isDaemon = true; name = "ryn-push"; start() }
        return url
    }

    /** 立即停止：关监听 socket 让 accept 退出，并关当前连接 socket 让读请求立即中断。 */
    fun stop() {
        running = false
        runCatching { clientSocket?.close() }
        clientSocket = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        thread?.interrupt()
    }

    /**
     * 处理一个连接；返回 true 表示已成功收到订阅，服务应关闭。
     * [deadline] 为本连接的总截止时间（毫秒时间戳），读请求头/请求体全程受其约束。
     */
    private fun handle(client: Socket, token: String, deadline: Long): Boolean {
        client.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            fun respond(code: Int, body: String) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                val reason = when (code) {
                    200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"
                    404 -> "Not Found"; else -> "Error"
                }
                val head = "HTTP/1.1 $code $reason\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\n" +
                    "X-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.write(bytes)
                out.flush()
            }
            // 每次读前按剩余总时限收紧 soTimeout：既防单次读无限等，
            // 也防慢发字节反复重置超时把连接拖过总截止时间
            fun refreshTimeout() {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) throw SocketTimeoutException("连接已超时")
                sock.soTimeout = minOf(remaining, READ_TIMEOUT_MS).toInt().coerceAtLeast(1)
            }
            // 逐字节读一行并在读的过程中限长，避免无换行的超长行先吃光内存再被拒；
            // 请求行与请求头共用 headerBytes 总量计数
            var headerBytes = 0
            fun readHeaderLine(): String? {
                val line = ByteArrayOutputStream()
                while (true) {
                    refreshTimeout()
                    val b = input.read()
                    if (b < 0) {
                        return if (line.size() == 0) null
                        else String(line.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
                    }
                    if (++headerBytes > MAX_HEADER_BYTES) throw HeaderTooLargeException()
                    if (b == '\n'.code) break
                    if (line.size() >= MAX_HEADER_LINE_BYTES) throw HeaderTooLargeException()
                    line.write(b)
                }
                return String(line.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
            }
            var method = ""
            var path = ""
            var contentLength = 0
            try {
                val requestLine = readHeaderLine() ?: return false
                val parts = requestLine.split(" ")
                if (parts.size < 2) return false
                method = parts[0]
                path = parts[1]
                var headerLines = 0
                while (true) {
                    val line = readHeaderLine() ?: break
                    if (line.isEmpty()) break
                    if (++headerLines > MAX_HEADER_LINES) throw HeaderTooLargeException()
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }
            } catch (_: HeaderTooLargeException) {
                runCatching { respond(400, page("请求过大", "请求内容超出限制，已断开。")) }
                return false
            } catch (_: SocketTimeoutException) {
                return false
            }
            val query = path.substringAfter("?", "")
            val givenToken = query.split("&").firstOrNull { it.startsWith("t=") }
                ?.removePrefix("t=") ?: ""
            val tokenOk = MessageDigest.isEqual(
                givenToken.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8)
            )
            if (!tokenOk) {
                respond(403, page("链接已失效", "请回到电视/手机设置里重新点「扫码添加」。"))
                return false
            }
            return when {
                method == "GET" && (path == "/" || path.startsWith("/?")) -> {
                    respond(200, formPage(token, error = null))
                    false
                }
                method == "POST" && (path == "/add" || path.startsWith("/add?")) -> {
                    if (contentLength !in 1..8192) {
                        respond(400, formPage(token, "内容太长，请检查订阅地址。"))
                        return false
                    }
                    val buf = ByteArray(contentLength)
                    var read = 0
                    try {
                        while (read < contentLength) {
                            refreshTimeout()
                            val n = input.read(buf, read, contentLength - read)
                            if (n < 0) break
                            read += n
                        }
                    } catch (_: SocketTimeoutException) {
                        return false
                    }
                    // 请求体完整性：实际读到的字节少于 Content-Length 说明连接中断，
                    // 不拿残缺表单当完整订阅处理
                    if (read < contentLength) {
                        respond(400, formPage(token, "内容未发送完整，请重新填写。"))
                        return false
                    }
                    // 畸形表单（如 %zz）会让 URLDecoder 抛 IllegalArgumentException，
                    // 回 400 表单页让用户重填，不让异常冒泡杀掉服务线程
                    val fields = try {
                        String(buf, 0, read, Charsets.UTF_8).split("&").mapNotNull {
                            val kv = it.split("=", limit = 2)
                            if (kv.size == 2) {
                                URLDecoder.decode(kv[0], "UTF-8") to
                                    URLDecoder.decode(kv[1], "UTF-8")
                            } else null
                        }.toMap()
                    } catch (_: IllegalArgumentException) {
                        respond(400, formPage(token, "表单内容格式不正确，请重新填写。"))
                        return false
                    }
                    val name = fields["name"]?.trim().orEmpty()
                    val subUrl = fields["url"]?.trim().orEmpty()
                    // 表单 maxlength=50 只是浏览器侧限制，POST 可绕过：
                    // 超长名直接 400，不让它进订阅库（入库侧另有同口径截断）
                    if (name.length > 50) {
                        respond(400, formPage(token, "订阅名称过长，请控制在 50 字以内。"))
                        false
                    } else if (!(subUrl.startsWith("http://") || subUrl.startsWith("https://")) ||
                        subUrl.length > 2048
                    ) {
                        respond(400, formPage(token, "订阅地址需以 http:// 或 https:// 开头。"))
                        false
                    } else {
                        respond(200, page("已发送", "订阅已推送到 Ryn Player，可以关掉这个页面了。"))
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
                // 排除虚拟网卡（VPN/隧道）：扫码地址给到 tun/wg 地址手机连不上
                val ifName = ni.name?.lowercase() ?: ""
                if (ifName.startsWith("tun") || ifName.startsWith("tap") ||
                    ifName.startsWith("utun") || ifName.startsWith("wg") ||
                    ifName.startsWith("ppp") || ifName.startsWith("ipsec") ||
                    ni.isVirtual
                ) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    // 只选 RFC1918 私有网段；CGNAT(100.64.0.0/10) 是运营商级
                    // NAT 地址，手机扫码通常连不通且不应绑，明确排除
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
            ?: candidates.firstOrNull { it.startsWith("172.") }
            ?: candidates.firstOrNull()
    }

    private fun isPrivateIpv4(b: ByteArray): Boolean {
        if (b.size != 4) return false
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        // 不含 100.64.0.0/10（CGNAT）：绑上也扫不通，宁可提示无局域网地址
        return a == 10 || a == 192 && c == 168 ||
            a == 172 && c in 16..31 ||
            a == 198 && c in 18..19 // 基准测试网段，个别网络环境下作为兜底
    }

    private fun page(title: String, message: String): String = """
        <!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Ryn Player · $title</title><style>
        body{font-family:sans-serif;background:#F5FBF8;color:#171D1B;margin:0;padding:32px 20px}
        .card{max-width:480px;margin:0 auto;background:#fff;border-radius:20px;padding:28px;
        box-shadow:0 4px 24px rgba(0,107,94,.12)}
        h1{font-size:22px;margin:0 0 12px} p{line-height:1.6;color:#3F4945}
        </style></head><body><div class="card"><h1>$title</h1><p>$message</p></div></body></html>
    """.trimIndent()

    private fun formPage(token: String, error: String?): String = """
        <!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Ryn Player · 添加订阅</title><style>
        body{font-family:sans-serif;background:#F5FBF8;color:#171D1B;margin:0;padding:32px 20px}
        .card{max-width:480px;margin:0 auto;background:#fff;border-radius:20px;padding:28px;
        box-shadow:0 4px 24px rgba(0,107,94,.12)}
        h1{font-size:22px;margin:0 0 6px} .sub{color:#3F4945;line-height:1.6;margin:0 0 18px}
        label{display:block;font-size:14px;color:#3F4945;margin:14px 0 6px}
        input{width:100%;box-sizing:border-box;padding:13px 14px;font-size:16px;
        border:1.5px solid #BFC9C4;border-radius:12px;background:#EFF5F2;color:#171D1B}
        button{width:100%;margin-top:22px;padding:15px;font-size:17px;font-weight:bold;
        border:0;border-radius:12px;background:#006B5E;color:#fff}
        .err{color:#DC2626;background:#FEF2F2;border-radius:10px;padding:10px 14px}
        </style></head><body><div class="card">
        <h1>添加订阅到 Ryn Player</h1>
        <p class="sub">把你的 M3U/TXT 订阅地址粘贴进来，点发送即可。这个页面 5 分钟后自动失效。</p>
        ${if (error != null) "<p class=\"err\">$error</p>" else ""}
        <form method="post" action="/add?t=$token">
        <label>订阅名称（可不填）</label>
        <input name="name" maxlength="50" placeholder="例如：我的订阅">
        <label>订阅地址</label>
        <input name="url" required maxlength="2048" inputmode="url"
               placeholder="https://example.com/iptv.m3u">
        <button type="submit">发送到 Ryn Player</button>
        </form></div></body></html>
    """.trimIndent()

    /** 请求行/请求头超出限长时抛出，handle 内转成 400 后断开。 */
    private class HeaderTooLargeException : Exception()

    companion object {
        const val TIMEOUT_MS = 5 * 60_000L
        // 单连接总时限与单次读超时上限（毫秒）
        private const val CONNECTION_TIMEOUT_MS = 15_000L
        private const val READ_TIMEOUT_MS = 5_000L
        // 请求头上限：头行数 / 单行字节 / 请求行+头总字节
        private const val MAX_HEADER_LINES = 64
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_HEADER_BYTES = 32 * 1024
    }
}
