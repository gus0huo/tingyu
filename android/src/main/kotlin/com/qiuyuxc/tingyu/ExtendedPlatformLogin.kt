package com.qiuyuxc.tingyu

import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.security.auth.x500.X500Principal
import org.json.JSONObject

/** Native QR authorization, with no server-side credential relay. */
internal class ExtendedPlatformLogin(private val transport: PlatformHttpTransport = PlatformHttp.transport) {
    fun create(platform: MusicPlatform): LoginChallenge = when (platform) {
        MusicPlatform.QQ -> {
            val response = transport.execute(PlatformHttpRequest(PlatformHttp.query("https://ssl.ptlogin2.qq.com/ptqrshow", mapOf(
                "appid" to "716027609", "e" to "2", "l" to "M", "s" to "3", "d" to "72", "v" to "4",
                "t" to System.currentTimeMillis().toString(), "daid" to "383", "pt_3rd_aid" to "100497308")),
                headers = mapOf("Referer" to "https://xui.ptlogin2.qq.com/")))
            val qrsig = response.cookies()["qrsig"].orEmpty(); require(qrsig.isNotBlank()) { "QQ 未返回二维码标识" }
            require(response.bytes.size in 8..1048576) { "QQ 登录二维码内容无效" }
            LoginChallenge(qrsig, "", image = response.bytes)
        }
        MusicPlatform.QISHUI -> {
            val response = transport.execute(PlatformHttpRequest(qishuiQrUrl("get_qrcode"))).json()
            val data = response.optJSONObject("data") ?: error("汽水未返回登录二维码")
            val token = data.getString("token"); val image = Base64.getDecoder().decode(data.getString("qrcode").substringAfter("base64,"))
            require(image.size in 8..1048576)
            val device = "1" + java.security.SecureRandom().nextLong().toString().removePrefix("-").padStart(18, '0').take(18)
            LoginChallenge(token, "", device = device, image = image)
        }
        else -> error("该平台不使用此扫码协议")
    }
    fun poll(platform: MusicPlatform, challenge: LoginChallenge): LoginPoll = when (platform) {
        MusicPlatform.QQ -> pollQq(challenge)
        MusicPlatform.QISHUI -> pollQishui(challenge)
        else -> error("该平台不使用此扫码协议")
    }
    private fun pollQq(challenge: LoginChallenge): LoginPoll {
        challenge.state.optString("session").takeIf(String::isNotBlank)?.let { return finishQq(it) }
        val query = mapOf("u1" to "https://graph.qq.com/oauth2.0/login_jump", "ptqrtoken" to PlatformHttp.hash33(challenge.key, 0).toString(),
            "ptredirect" to "0", "h" to "1", "t" to "1", "g" to "1", "from_ui" to "1", "ptlang" to "2052",
            "action" to "0-0-${System.currentTimeMillis()}", "js_ver" to "20102616", "js_type" to "1", "pt_uistyle" to "40",
            "aid" to "716027609", "daid" to "383", "pt_3rd_aid" to "100497308", "has_onekey" to "1")
        val response = transport.execute(PlatformHttpRequest(PlatformHttp.query("https://ssl.ptlogin2.qq.com/ptqrlogin", query),
            cookie = "qrsig=${challenge.key}", headers = mapOf("Referer" to "https://xui.ptlogin2.qq.com/")))
        val args = ptui(response.text())
        val stage = when (args.firstOrNull()) { "0" -> LoginStage.AUTHORIZED; "65" -> LoginStage.EXPIRED
            "67" -> LoginStage.CONFIRMING; "66" -> LoginStage.WAITING; else -> error("QQ 返回未知的登录状态") }
        if (stage != LoginStage.AUTHORIZED) return LoginPoll(stage)
        val redirect = URI(args.getOrNull(2) ?: error("QQ 登录响应缺少跳转地址"))
        require(redirect.scheme == "https" && redirect.host in setOf("ptlogin2.qq.com", "ssl.ptlogin2.qq.com", "ssl.ptlogin2.graph.qq.com") && redirect.path == "/check_sig") { "QQ 登录跳转地址无效" }
        val uin = queryValue(redirect, "uin") ?: error("QQ 登录缺少账号标识")
        val sig = queryValue(redirect, "ptsigx") ?: error("QQ 登录缺少签名")
        val exchange = PlatformHttp.query("https://ssl.ptlogin2.graph.qq.com/check_sig", mapOf("uin" to uin, "pttype" to "1", "service" to "ptqrlogin",
            "nodirect" to "0", "ptsigx" to sig, "s_url" to "https://graph.qq.com/oauth2.0/login_jump", "ptlang" to "2052",
            "ptredirect" to "100", "aid" to "716027609", "daid" to "383", "pt_3rd_aid" to "100497308"))
        val cookies = transport.execute(PlatformHttpRequest(exchange, headers = mapOf("Referer" to "https://xui.ptlogin2.qq.com/"))).cookies()
        val skey = cookies["p_skey"].orEmpty(); require(skey.isNotBlank()) { "QQ 未返回授权凭据，请重新扫码" }
        val auth = mapOf("response_type" to "code", "client_id" to "100497308", "redirect_uri" to "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/",
            "scope" to "get_user_info,get_app_friends", "state" to "state", "switch" to "", "from_ptlogin" to "1", "src" to "1", "update_auth" to "1",
            "openapi" to "1010_1030", "g_tk" to PlatformHttp.hash33(skey).toString(), "auth_time" to System.currentTimeMillis().toString(), "ui" to java.util.UUID.randomUUID().toString().replace("-", ""))
        val oauth = transport.execute(PlatformHttpRequest("https://graph.qq.com/oauth2.0/authorize", PlatformHttp.form(auth),
            cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }, "application/x-www-form-urlencoded", mapOf("Referer" to "https://graph.qq.com/")))
        val location = URI(oauth.header("Location") ?: error("QQ 未返回授权码"))
        require(location.scheme == "https" && location.host == "y.qq.com") { "QQ 授权跳转地址无效" }
        val code = queryValue(location, "code") ?: error("QQ 授权码缺失")
        val client = QqPlatformApi("", transport)
        val data = client.module("QQConnectLogin.LoginServer", "QQLogin", JSONObject().put("code", code), signed = true, authenticated = false)
        val uid = find(data, listOf("musicid", "str_musicid", "uin", "userid"))
        val key = find(data, listOf("musickey", "str_music_key", "qqmusic_key", "qm_keyst"))
        require(uid.toLongOrNull()?.let { it > 0 } == true && key.isNotBlank()) { "QQ 未返回完整的音乐账号凭据" }
        val nickname = args.getOrNull(5).orEmpty().ifBlank { "QQ 听友" }
        val state = JSONObject().put("userid", uid).put("musickey", key).put("nickname", nickname)
            .put("encrypt_uin", find(data, listOf("encryptUin", "encrypt_uin")))
        challenge.state.put("session", state.toString()); challenge.authorized = true
        return finishQq(state.toString())
    }
    private fun finishQq(session: String): LoginPoll {
        // Confirm music-service authorization, not merely a successful QQ scan.
        val client = QqPlatformApi(session, transport)
        client.playlists(0)
        return LoginPoll(LoginStage.AUTHORIZED, AuthorizedAccount(client.profile(), session))
    }
    private fun pollQishui(challenge: LoginChallenge): LoginPoll {
        challenge.state.optString("session").takeIf(String::isNotBlank)?.let { return finishQishui(it) }
        val data = transport.execute(PlatformHttpRequest(qishuiQrUrl("check_qrcode", challenge.key))).json().optJSONObject("data")
            ?: error("汽水未返回登录状态")
        when (data.optString("status")) {
            "new", "waiting", "unscanned" -> return LoginPoll(LoginStage.WAITING)
            "scanned", "scan" -> return LoginPoll(LoginStage.CONFIRMING)
            "expired", "cancelled", "canceled" -> return LoginPoll(LoginStage.EXPIRED)
            "confirmed" -> Unit
            else -> error("汽水返回未知的登录状态")
        }
        val code = ExtendedJson.text(data, "code", "auth_code"); require(code.isNotBlank())
        val accessRaw = transport.execute(PlatformHttpRequest(QishuiPlatformApi.query("open.qishui.com", "/access/code/get/", challenge.device, mapOf("auth_code" to code)))).json()
        val access = accessRaw.optJSONObject("data") ?: accessRaw
        val accessCode = access.optString("access_code"); val openId = ExtendedJson.text(access, "open_id", "open_uid")
        require(accessCode.isNotBlank() && openId.isNotBlank()) { "汽水未返回完整的账号授权" }
        val guard = freshGuard()
        val response = transport.execute(PlatformHttpRequest("https://open-client.douyin.com/passport/open/get_access_ticket/?aid=1128&client_key=${QishuiPlatformApi.CLIENT}&device_platform=android",
            PlatformHttp.form(mapOf("access_code" to accessCode, "open_id" to openId)), type = "application/x-www-form-urlencoded",
            headers = mapOf("bd-ticket-guard-version" to "1", "bd-ticket-guard-client-csr" to guard.second)))
        val encoded = response.header("bd-ticket-guard-server-data") ?: error("汽水未返回登录票据")
        val ticket = JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
        val cert = ticket.getString("client_cert").let { if (it.contains("-----BEGIN")) Base64.getEncoder().encodeToString(it.toByteArray()) else it }
        val state = JSONObject().put("device", challenge.device).put("ticket", ticket.getString("ticket")).put("cert", cert)
            .put("ts_sign", ticket.getString("ts_sign")).put("key", guard.first).put("access_code", accessCode).put("open_id", openId)
            .put("expires", System.currentTimeMillis() / 1000 + 6 * 3600).put("userid", "")
        challenge.state.put("session", state.toString()); challenge.authorized = true
        return finishQishui(state.toString())
    }
    private fun finishQishui(session: String): LoginPoll {
        val state = JSONObject(session)
        val profile = QishuiPlatformApi(session, transport).profile()
        state.put("userid", profile.userId).put("nickname", profile.nickname)
        return LoginPoll(LoginStage.AUTHORIZED, AuthorizedAccount(profile, state.toString()))
    }
    companion object {
        fun ptui(raw: String): List<String> {
            val body = raw.substringAfter("ptuiCB(", "").substringBeforeLast(')', "")
            require(body.isNotBlank()) { "QQ 登录响应格式错误" }
            val values = mutableListOf<String>(); val part = StringBuilder(); var quoted = false; var escaped = false
            for (char in body) {
                if (quoted) {
                    when { escaped -> { part.append(char); escaped = false }; char == '\\' -> escaped = true
                        char == '\'' -> { values += part.toString(); part.clear(); quoted = false }; else -> part.append(char) }
                } else if (char == '\'') quoted = true
            }
            require(!quoted && !escaped); return values
        }
        private fun queryValue(uri: URI, name: String): String? = uri.rawQuery?.split('&')?.firstNotNullOfOrNull {
            if (it.substringBefore('=') == name) java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") else null
        }
        private fun find(json: JSONObject, names: List<String>, depth: Int = 0): String {
            if (depth > 8) return ""
            ExtendedJson.text(json, *names.toTypedArray()).takeIf(String::isNotBlank)?.let { return it }
            json.keys().forEach { key -> (json.opt(key) as? JSONObject)?.let { child ->
                find(child, names, depth + 1).takeIf(String::isNotBlank)?.let { return it }
            } }
            return ""
        }
        fun qishuiQrUrl(path: String, token: String? = null): String {
            require(path in setOf("get_qrcode", "check_qrcode"))
            val params = linkedMapOf("aid" to "1128", "client_key" to QishuiPlatformApi.CLIENT,
                "scope" to "user_info,luna.openapi.platform.interaction,luna.openapi.platform.me_tab,luna.commerce.openapi_platform.vip_info",
                "state" to "", "next" to "", "jump_type" to "native", "optional_scope_check" to "", "optional_scope_uncheck" to "",
                "customize_params" to "{\"source\":\"pc_auth\",\"not_skip_confirm\":\"true\"}", "source_from" to "native", "device_platform" to "android",
                "app_identity" to "82a0737a3f8d93d9958c8a7938bbc365", "signature" to "cf9024ea72d9c71813238b13ea107a3d")
            if (token != null) { params["token"] = token; params["timestamp"] = System.currentTimeMillis().toString() }
            return PlatformHttp.query("https://open.douyin.com/oauth/$path/", params)
        }
        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val bytes = parts.fold(ByteArray(0)) { out, part -> out + part }
            val length = when { bytes.size < 128 -> byteArrayOf(bytes.size.toByte()); bytes.size < 256 -> byteArrayOf(0x81.toByte(), bytes.size.toByte())
                else -> byteArrayOf(0x82.toByte(), (bytes.size shr 8).toByte(), bytes.size.toByte()) }
            return byteArrayOf(tag.toByte()) + length + bytes
        }
        fun freshGuard(): Pair<String, String> {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val info = der(0x30, der(2, byteArrayOf(0)), X500Principal("CN=bd-ticket-guard").encoded, pair.public.encoded, der(0xa0))
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(info); sign() }
            val algorithm = der(0x30, der(6, byteArrayOf(0x2a,0x86.toByte(),0x48,0xce.toByte(),0x3d,4,3,2)))
            val csr = der(0x30, info, algorithm, der(3, byteArrayOf(0), signature))
            val pem = "-----BEGIN CERTIFICATE REQUEST-----\n" + Base64.getEncoder().encodeToString(csr).chunked(64).joinToString("\n") + "\n-----END CERTIFICATE REQUEST-----\n"
            return Base64.getEncoder().encodeToString(pair.private.encoded) to Base64.getEncoder().encodeToString(pem.toByteArray())
        }
    }
}
