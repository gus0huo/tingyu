package com.qiuyuxc.tingyu

internal enum class MusicPlatform(val id: String, val label: String, val icon: Int, val home: String) {
    NETEASE("netease", "网易云音乐", R.drawable.ic_platform_netease, "https://music.163.com/"),
    KUGOU("kugou", "酷狗概念版", R.drawable.ic_platform_kugou, "https://www.kugou.com/lite/"),
    QQ("qq", "QQ 音乐", R.drawable.ic_tab_music, "https://y.qq.com/"),
    KUWO("kuwo", "酷我音乐", R.drawable.ic_tab_music, "https://www.kuwo.cn/"),
    QISHUI("qishui", "汽水音乐", R.drawable.ic_tab_music, "https://music.douyin.com/");

    val shortName: String get() = when (this) {
        NETEASE -> "网易云"; KUGOU -> "酷狗"; QQ -> "QQ 音乐"; KUWO -> "酷我"; QISHUI -> "汽水"
    }
    val lxId: String get() = when (this) {
        NETEASE -> "wy"; KUGOU -> "kg"; QQ -> "tx"; KUWO -> "kw"; QISHUI -> "qs"
    }
    val extended: Boolean get() = this == QQ || this == KUWO || this == QISHUI
    val canReadComments: Boolean get() = this != QISHUI
    val canWriteComments: Boolean get() = this == NETEASE || this == KUGOU || this == QQ
    val canReplyComments: Boolean get() = this == NETEASE || this == KUGOU
    val canLikeComments: Boolean get() = canWriteComments
    val canWriteFavorites: Boolean get() = this == NETEASE || this == KUGOU || this == QQ
    val connectionHint: String get() = when (this) {
        KUWO -> "连接网页登录，读取账号推荐歌单；暂不支持自建歌单和收藏写入"
        QISHUI -> "抖音扫码授权，读取账号歌单；播放需启用支持 qs 的洛雪音源"
        else -> "同步喜欢的歌曲和歌单，在这里直接播放"
    }

    companion object {
        fun fromId(id: String?): MusicPlatform? = entries.firstOrNull { it.id == id }
        fun fromLx(id: String): MusicPlatform? = entries.firstOrNull { it.lxId == id }
    }
}

internal data class PlatformProfile(
    val platform: MusicPlatform,
    val userId: String,
    val nickname: String,
    val avatar: String = "",
    val connectedAt: Long = System.currentTimeMillis(),
)

internal data class DisplayIdentity(val nickname: String, val avatar: String, val platform: MusicPlatform?)

/** Platform identity and the local collection never share identifiers or storage keys. */
internal data class IdentitySettings(
    val nickname: String = "音乐听友",
    val avatar: String = "",
    val source: String? = null,
) {
    fun onLinked(platform: MusicPlatform): IdentitySettings =
        if (source == null) copy(source = platform.id) else this

    fun onDisconnected(platform: MusicPlatform): IdentitySettings =
        if (source == platform.id) copy(source = LOCAL) else this

    fun display(accounts: List<PlatformProfile>): DisplayIdentity {
        val main = accounts.firstOrNull { it.platform.id == source }
        return if (main != null) DisplayIdentity(main.nickname, main.avatar, main.platform)
        else DisplayIdentity(nickname.ifBlank { "音乐听友" }, avatar, null)
    }

    companion object { const val LOCAL = "local" }
}
