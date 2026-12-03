package com.qiuyuxc.tingyu

import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtendedPlatformTest {
    private fun response(text: String, headers: Map<String, List<String>> = emptyMap()) =
        PlatformHttpResponse(200, text.toByteArray(), headers)
    private val qqSession = """{"userid":"42","musickey":"test-key","nickname":"听友"}"""
    private fun session(): JSONObject {
        val key = ExtendedPlatformLogin.freshGuard().first
        return JSONObject().put("userid", "42").put("device", "login-device").put("ticket", "test-ticket")
            .put("cert", "test-cert").put("ts_sign", "test-ts").put("key", key)
            .put("expires", System.currentTimeMillis() / 1000 + 300)
    }

    @Test fun fiveIdentitiesKeepPlatformAndLxNamespacesDistinct() {
        assertEquals(5, MusicPlatform.entries.size)
        for (platform in MusicPlatform.entries) {
            assertEquals(platform, MusicPlatform.fromId(platform.id))
            assertEquals(platform, MusicPlatform.fromLx(platform.lxId))
            assertEquals(platform.lxId, AudioTrack.from(PlatformTrack(platform, "42", "歌", "人")).source)
        }
        assertFalse(MusicPlatform.KUWO.canWriteFavorites)
        assertFalse(MusicPlatform.QISHUI.canReadComments)
        assertTrue(MusicPlatform.QQ.canWriteComments)
        assertFalse(MusicPlatform.QQ.canReplyComments)
        for (platform in MusicPlatform.entries.filter { it.extended }) {
            assertNull(AudioQuality.HIRES.membershipTier(platform))
            assertEquals(4, AudioQuality.forPlatform(platform).size)
        }
    }

    @Test fun accountTransportRejectsUntrustedHostsAndHeaderInjection() {
        for (url in listOf("http://u.y.qq.com/", "https://u.y.qq.com.evil.test/", "https://user@u.y.qq.com/", "https://u.y.qq.com:444/")) {
            assertThrows(IllegalArgumentException::class.java) { PlatformHttp.validate(PlatformHttpRequest(url)) }
        }
        assertThrows(IllegalArgumentException::class.java) { PlatformHttp.validate(PlatformHttpRequest("https://u.y.qq.com/", cookie = "a=b\r\nInjected: yes")) }
        assertThrows(IllegalArgumentException::class.java) { PlatformHttp.validate(PlatformHttpRequest("https://u.y.qq.com/", headers = mapOf("X\nY" to "z"))) }
        PlatformHttp.validate(PlatformHttpRequest("https://open.douyin.com/api/luna/v1/platform/search/"))
    }

    @Test fun invalidJsonCannotExposeAccountResponse() {
        val error = assertThrows(java.io.IOException::class.java) { response("secret-session-not-json").json() }
        assertFalse(error.message.orEmpty().contains("secret"))
    }

    @Test fun mismatchedPlatformCannotReachAnotherAccountsTransport() {
        val track = PlatformTrack(MusicPlatform.NETEASE, "42", "歌", "人")
        val client = PlatformLibraryClient(PlatformProfile(MusicPlatform.QQ, "42", "听友"), qqSession)
        assertThrows(IllegalArgumentException::class.java) { client.stream(track) }
        assertThrows(IllegalArgumentException::class.java) { client.tracks(PlatformPlaylist(MusicPlatform.KUWO, "1", "单", 1)) }
        val discovery = PlatformDiscoveryClient(MusicPlatform.QQ, qqSession)
        assertThrows(IllegalArgumentException::class.java) { discovery.postComment(track, "评论") }
        assertThrows(IllegalArgumentException::class.java) { discovery.likeComment(track, PlatformComment("1", "人", "话"), true) }
    }

    @Test fun confirmedQishuiAuthorizationRetriesProfileWithoutExchangingCodeAgain() {
        val state = session()
        val challenge = LoginChallenge("qr", "", authorized = true, state = JSONObject().put("session", state.toString()))
        var calls = 0
        val login = ExtendedPlatformLogin(PlatformHttpTransport { request ->
            assertEquals("/api/luna/v1/platform/me/info/", URI(request.url).path)
            if (calls++ == 0) throw java.io.IOException("temporary")
            response("""{"data":{"my_info":{"id":"42","nickname":"听友"}}}""")
        })
        assertThrows(java.io.IOException::class.java) { login.poll(MusicPlatform.QISHUI, challenge) }
        assertEquals("42", login.poll(MusicPlatform.QISHUI, challenge).account!!.profile.userId)
        assertEquals(2, calls)
    }

    @Test fun qqSignaturesMatchIndependentDesktopVectors() {
        assertEquals("zzcec1b555gzqzg7laztguyjl2bu20r6x1w50c55f60", QqPlatformApi.sign("123"))
        assertEquals("zzcfb3415bc4nfoxmd9uik71mkomtubjfjp141a1cbbcc", QqPlatformApi.sign("hello world"))
        assertEquals("zzcf47b78apso27mjjbbzgbof0szikfkvyqc7fc3a2b5", QqPlatformApi.sign("jixun.uk"))
    }

    @Test fun qqNativeAndLxKeepNumericSongIdAndMediaMid() {
        val track = ExtendedJson.qqTrack(JSONObject("""{"mid":"song-mid","id":123,"name":"歌","interval":180,"singer":[{"name":"人"}],"album":{"mid":"album-mid","name":"专辑"},"file":{"media_mid":"media-mid","size_flac":2000}}"""))!!
        assertEquals("123", track.audioId)
        assertEquals("media-mid", track.fileId)
        assertEquals(180000L, track.durationMs)
        val info = LxSource.musicInfo(track)
        assertEquals(123L, info.getLong("songId"))
        assertEquals("media-mid", info.getString("strMediaMid"))
        assertEquals("album-mid", info.getString("albumMid"))
    }

    @Test fun qqOwnFavoritesAndCollectedPlaylistsStaySeparate() {
        val client = QqPlatformApi(qqSession, PlatformHttpTransport { request ->
            PlatformHttp.validate(request)
            assertTrue(request.cookie.contains("qm_keyst=test-key"))
            if (request.body != null) response("""{"req_1":{"code":0,"data":{"v_playlist":[{"dirId":201,"dirName":"我喜欢","songNum":2},{"dirId":5,"tid":12345,"dirName":"自建"}]}}}""")
            else response("""{"code":0,"data":{"totaldiss":1,"cdlist":[{"dissid":98765,"dissname":"收藏歌单"}]}}""")
        })
        val lists = client.playlists(0)
        assertFalse(lists.more)
        assertEquals(listOf("201", "12345", "98765"), lists.items.map { it.id })
        assertTrue(lists.items[0].favorites)
        assertEquals("201", lists.items[0].listId)
        assertTrue(lists.items[1].owned)
        assertFalse(lists.items[2].owned)
    }

    @Test fun qqFavoriteFolderUsesItsSpecialRequestAndNumericDeleteId() {
        val calls = mutableListOf<PlatformHttpRequest>()
        val client = QqPlatformApi(qqSession, PlatformHttpTransport { request ->
            calls += request
            if (request.body != null) response("""{"req_1":{"code":0,"data":{"songlist":[]}}}""") else response("""{"code":0}""")
        })
        val list = PlatformPlaylist(MusicPlatform.QQ, "201", "喜欢", 0, favorites = true, owned = true, listId = "201")
        client.tracks(list, 0)
        val param = JSONObject(calls[0].body!!).getJSONObject("req_1").getJSONObject("param")
        assertEquals(0, param.getInt("disstid"))
        assertEquals(201, param.getInt("dirid"))
        assertTrue(param.getString("enc_host_uin").isNotBlank())
        client.setFavorite(PlatformTrack(MusicPlatform.QQ, "mid", "歌", "人", audioId = "123"), false, PlatformLibrary(listOf(list), emptyMap()))
        assertTrue(calls.last().url.contains("ids=123"))
        assertFalse(calls.last().url.contains("ids=mid"))
    }

    @Test fun qqSearchFallsBackToSignedNativeSearchWithoutSendingAccountCookie() {
        var calls = 0
        val page = QqPlatformApi(qqSession, PlatformHttpTransport { request ->
            calls++
            assertEquals("", request.cookie)
            if (calls == 1) response("""{"code":-1}""") else {
                assertTrue(request.url.contains("musics.fcg?sign=zzc"))
                val raw = JSONObject(request.body!!)
                assertFalse(raw.getJSONObject("comm").has("authst"))
                response("""{"req_1":{"code":0,"data":{"body":{"song":{"list":[{"mid":"mid","name":"歌"}],"totalnum":1}}}}}""")
            }
        }).search("歌", 0)
        assertEquals("mid", page.items.single().id)
        assertEquals(2, calls)
    }

    @Test fun qqQrStatusesAndForeignRedirectAreHandledBeforeCredentialExchange() {
        for ((code, stage) in mapOf("66" to LoginStage.WAITING, "67" to LoginStage.CONFIRMING, "65" to LoginStage.EXPIRED)) {
            val result = ExtendedPlatformLogin(PlatformHttpTransport { response("ptuiCB('$code','0','','0','状态','名字');") })
                .poll(MusicPlatform.QQ, LoginChallenge("qrsig", ""))
            assertEquals(stage, result.stage)
        }
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            ExtendedPlatformLogin(PlatformHttpTransport { calls++; response("ptuiCB('0','0','https://evil.test/check_sig?uin=42&ptsigx=x','0','成功','名字');") })
                .poll(MusicPlatform.QQ, LoginChallenge("qrsig", ""))
        }
        assertEquals(1, calls)
    }

    @Test fun qqMissingSuccessCodeIsNeverAcceptedAsSuccessfulWrite() {
        val client = QqPlatformApi(qqSession, PlatformHttpTransport { response("""{"message":"ok"}""") })
        assertThrows(IllegalArgumentException::class.java) {
            client.likeComment(PlatformTrack(MusicPlatform.QQ, "mid", "歌", "人"), PlatformComment("c", "人", "话"), true)
        }
    }

    @Test fun kuwoRejectsInvalidSessionBeforeNetworkAndAcceptsValidWebsidFallback() {
        for (sid in listOf("0", "bad;cookie", "bad\nvalue")) {
            val session = JSONObject().put("userid", "42").put("sid", sid).toString()
            assertThrows(IllegalArgumentException::class.java) { KuwoPlatformApi(session, PlatformHttpTransport { error("must not request") }).profile() }
        }
        val client = KuwoPlatformApi("""{"userid":"42","sid":"0","websid":"valid-session"}""", PlatformHttpTransport { request ->
            assertTrue(request.cookie.contains("sid=valid-session"))
            response("""{"code":200,"data":{"list":[]}}""")
        })
        assertEquals("42", client.profile().userId)
    }

    @Test fun kuwoRecommendationFeedNeverBecomesFavoritesJustBecauseOfItsName() {
        val api = KuwoPlatformApi("""{"userid":"42","sid":"session"}""", PlatformHttpTransport {
            response("""{"code":200,"data":{"list":[{"id":10,"name":"我喜欢","isDefault":1}]}}""")
        })
        assertFalse(api.playlists(0).items.single().favorites)
        assertThrows(IllegalStateException::class.java) {
            api.setFavorite(PlatformTrack(MusicPlatform.KUWO, "1", "歌", "人"), true, PlatformLibrary(emptyList(), emptyMap()))
        }
    }

    @Test fun qishuiAccountListsKeepIndependentOpaqueCursorsAndDeduplicate() {
        val state = session(); val requests = mutableListOf<PlatformHttpRequest>()
        val api = QishuiPlatformApi(state.toString(), PlatformHttpTransport { request ->
            requests += request
            assertEquals("test-ticket", request.headers["access-token"])
            assertEquals("42", JSONObject(request.body!!).getJSONObject("common_params").getString("user_id"))
            when (requests.size) {
                1 -> response("""{"data":{"playlists":[{"base_info":{"id":"1","title":"自建","owner_id":"42"}}],"has_more":false}}""")
                2 -> response("""{"data":{"mixed_collections":[{"playlist":{"base_info":{"id":"1","title":"重复"}}},{"playlist":{"base_info":{"id":"2","title":"收藏","owner_id":"99"}}}],"has_more":true,"next_cursor":"opaque:next"}}""")
                else -> {
                    assertEquals("/api/luna/v1/platform/me/collection/mixed/", URI(request.url).path)
                    assertEquals("opaque:next", JSONObject(request.body!!).getString("cursor"))
                    response("""{"data":{"mixed_collections":[],"has_more":false}}""")
                }
            }
        })
        val page = api.playlists(0)
        assertTrue(page.more)
        assertEquals(listOf("1", "2"), page.items.map { it.id })
        assertEquals("99", page.items[1].ownerId)
        assertFalse(api.playlists(1).more)
        assertEquals(3, requests.size)
    }

    @Test fun qishuiStuckCursorAndExpiredTicketFailExplicitly() {
        val state = session()
        val api = QishuiPlatformApi(state.toString(), PlatformHttpTransport { response("""{"data":{"playlists":[],"has_more":true,"next_cursor":""}}""") })
        assertThrows(IllegalArgumentException::class.java) { api.playlists(0) }
        state.put("expires", 1)
        assertThrows(IllegalArgumentException::class.java) {
            QishuiPlatformApi(state.toString(), PlatformHttpTransport { error("expired ticket must not leave device") }).profile()
        }
    }

    @Test fun expiredPublicQishuiTokenRefreshesWithoutMisreportingAccountLoginFailure() {
        var tokens = 0; var searches = 0
        val api = QishuiPlatformApi(session().put("device", "public-token-test").toString(), PlatformHttpTransport { request ->
            if (URI(request.url).path.endsWith("/client/token/get/")) {
                tokens++; response("""{"client_token":"public-$tokens"}""")
            } else {
                searches++
                assertEquals("public-$searches", request.headers["access-token"])
                if (searches == 1) response("""{"err_no":0,"data":{"error_code":28001008}}""")
                else response("""{"data":{"result_groups":[{"id":"tracks","data":[],"has_more":false}]}}""")
            }
        })
        assertTrue(api.search("测试", 0).items.isEmpty())
        assertEquals(2, tokens)
        assertEquals(2, searches)
    }

    @Test fun qishuiSongPagesPreserveOwnerAndOpaqueCursor() {
        var calls = 0
        val api = QishuiPlatformApi(session().toString(), PlatformHttpTransport { request ->
            val body = JSONObject(request.body!!)
            assertEquals("owner", body.getString("owner_id"))
            assertEquals(if (calls++ == 0) "0" else "song:next", body.getString("cursor"))
            response("""{"data":{"media_entities":[{"entity":{"track_wrapper":{"track":{"id":"42","name":"歌","duration":180000,"artists":[{"name":"人"}]}}}}],"has_more":${calls == 1},"next_cursor":"song:next"}}""")
        })
        val list = PlatformPlaylist(MusicPlatform.QISHUI, "1", "单", 1, ownerId = "owner")
        assertEquals(180000L, api.tracks(list, 0).items.single().durationMs)
        assertFalse(api.tracks(list, 1).more)
    }

    @Test fun qishuiLyricsConvertMillisecondWordLinesWithoutDamagingLrc() {
        assertEquals("[00:01.000]你好\n[00:03.000]世界", QishuiPlatformApi.normalizeLyrics("[1000,900]<0,300,0>你<300,600,0>好\n[3000,1000]<0,1000,0>世界"))
        assertEquals("[00:01.00]原歌词", QishuiPlatformApi.normalizeLyrics("[00:01.00]原歌词"))
    }

    private data class Der(val raw: ByteArray, val content: ByteArray)
    private fun children(bytes: ByteArray): List<Der> {
        var at = 0
        val result = mutableListOf<Der>()
        while (at < bytes.size) {
            val start = at++
            var size = bytes[at++].toInt() and 255
            if (size >= 128) { val count = size and 127; size = 0; repeat(count) { size = (size shl 8) or (bytes[at++].toInt() and 255) } }
            val end = at + size
            result += Der(bytes.copyOfRange(start, end), bytes.copyOfRange(at, end)); at = end
        }
        return result
    }

    @Test fun qishuiCsrAndTicketGuardHaveVerifiableEcdsaSignatures() {
        val pair = ExtendedPlatformLogin.freshGuard()
        val pem = String(Base64.getDecoder().decode(pair.second))
        val encoded = pem.lineSequence().filterNot { it.startsWith("---") }.joinToString("")
        val csr = children(children(Base64.getDecoder().decode(encoded)).single().content)
        val publicKeyBytes = children(csr[0].content)[2].raw
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeyBytes))
        assertTrue(Signature.getInstance("SHA256withECDSA").run { initVerify(publicKey); update(csr[0].raw); verify(csr[2].content.drop(1).toByteArray()) })
        val state = session().put("key", pair.first)
        val header = QishuiPlatformApi.guardHeaders(state, "/me/info/", 100)
        val content = JSONObject(String(Base64.getDecoder().decode(header.getValue("bd-ticket-guard-client-data"))))
        assertEquals("ticket,path,timestamp", content.getString("req_content"))
        val signature = Base64.getDecoder().decode(content.getString("req_sign"))
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey); update("ticket=test-ticket&path=/api/luna/v1/platform/me/info/&timestamp=100".toByteArray()); verify(signature)
        })
        assertFalse(Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey); update("ticket=test-ticket&path=/different/&timestamp=100".toByteArray()); verify(signature)
        })
    }
}
