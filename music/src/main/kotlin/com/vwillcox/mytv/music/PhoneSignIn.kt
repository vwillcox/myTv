package com.vwillcox.mytv.music

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.vwillcox.mytv.music.data.friendly
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * A page for signing in from a phone, which has a real keyboard and the password already saved. It runs only while the
 * sign-in screen is open, and only for whoever scanned the code on the TV.
 */
class PhoneSignIn(private val app: MusicApp, private val suggested: () -> String, port: Int) : NanoHTTPD(port) {
    private val token = SecureRandom().let { r -> (1..12).map { "abcdefghjkmnpqrstuvwxyz23456789"[r.nextInt(31)] }.joinToString("") }
    val address: String? get() = localAddress()?.let { "http://$it:$listeningPort/$token" }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri.trim('/') != token) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Scan the code shown on the TV.")
        if (session.method != Method.POST) return page(suggested(), null)
        session.parseBody(HashMap())
        fun field(name: String) = session.parameters[name]?.firstOrNull().orEmpty()
        val server = field("server")
        return try {
            runBlocking { app.signIn(server, field("user").trim(), field("password")) }
            page(server, "Signed in. The TV has the rest.", done = true)
        } catch (e: Exception) {
            page(server, e.friendly())
        }
    }

    private fun page(server: String, message: String?, done: Boolean = false): Response {
        val form = if (done) "" else """<form method="post" accept-charset="utf-8">
<label>Music Assistant's address<input name="server" value="${server.html()}" placeholder="192.168.1.10" autocapitalize="none" autocorrect="off" required></label>
<label>User name<input name="user" autocomplete="username" autocapitalize="none" autocorrect="off" required></label>
<label>Password<input name="password" type="password" autocomplete="current-password" required></label>
<button>Sign in</button></form>"""
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", """<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>myTV Music</title><style>
:root{color-scheme:light dark}body{font:16px/1.45 system-ui,sans-serif;max-width:440px;margin:0 auto;padding:24px 16px}
h1{font-weight:500;font-size:26px}label{display:block;margin:14px 0}input{display:block;box-sizing:border-box;width:100%;margin-top:4px;padding:11px 12px;border-radius:10px;border:1px solid #8886;font:inherit}
button{margin-top:8px;padding:11px 22px;border:0;border-radius:99px;background:#7b2fbe;color:#fff;font:inherit;font-weight:600}p{font-weight:500}</style>
<h1>myTV Music</h1>${message?.let { "<p role=\"status\">${it.html()}</p>" }.orEmpty()}$form</html>""").apply { addHeader("Referrer-Policy", "no-referrer") }
    }

    private fun String.html() = replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    companion object {
        fun start(app: MusicApp, suggested: () -> String): PhoneSignIn? = listOf(8688, 8689, 0).firstNotNullOfOrNull { port ->
            PhoneSignIn(app, suggested, port).takeIf { runCatching { it.start(SOCKET_READ_TIMEOUT, true) }.isSuccess }
        }

        private fun localAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()

        fun qr(text: String, size: Int = 480): Bitmap {
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
            return Bitmap.createBitmap(IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else -1 }, size, size, Bitmap.Config.ARGB_8888)
        }
    }
}
