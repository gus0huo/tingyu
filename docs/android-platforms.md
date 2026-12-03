# Android 五平台接入 · 0.13.0 测试版

目录、账号资料与播放音源分离。搜索和歌单返回平台曲目 ID；播放时按各平台首选尝试内置接口或 LX 脚本。
保留同平台全部失败后才跨平台搜索、同版本优先、引擎开播后记录成功音源的流程。

## 能力范围

下表的“已接入”表示代码已实现，不等于已用真实账号验收。

| 功能 | QQ 音乐 | 酷我音乐 | 汽水音乐 |
| --- | --- | --- | --- |
| 登录 | QQ App 扫码确认 | 内嵌酷我官网，由用户登录后连接 | 抖音扫码授权汽水 |
| 账号资料 | 原生资料接口 | 官网会话中的身份资料；推荐接口可访问性检查 | 绑定设备与 ECDSA 票据的资料接口 |
| 自建 / 收藏歌单 | 已接入，独立分页 | 尚未接入；当前仅展示账号推荐歌单 | 已接入，分别保存不透明分页游标 |
| 喜欢的歌曲 | 专用 dirId=201 读取、添加和取消后重新同步确认 | 尚未接入 | 尚未接入专用喜欢列表 |
| 搜索 / 排行榜 | 已接入；搜索含签名备用通道 | 已接入 | 已接入 |
| 推荐 | 账号每日推荐 / 电台 | 推荐歌单中的歌曲 | 平台推荐流 |
| 歌词 | 原生歌词 | 时间轴歌词 | 毫秒逐字格式转换为行级 LRC |
| 评论读取 | 热门 / 最新 | 热门 / 最新 | 尚未接入 |
| 评论写入 | 发表 / 点赞；回复尚未接入 | 尚未接入 | 尚未接入 |
| 播放 | 账号接口与公开播放路径，或 tx 脚本 | 内置路径或 kw 脚本 | 仅声明支持 qs 的脚本 |
| 会员状态 | 暂未接入可核验资料，保持未知 | 同左 | 同左 |

网易云与酷狗概念版继续使用原有接口。新增平台尚未达到它们的全部功能覆盖范围。
不支持的收藏或评论操作会明确提示或禁用，不写入本地假状态。
酷我账号推荐歌单不当作自建、收藏或喜欢列表，也不能单凭此接口证明完整账号授权。
汽水票据当前按六小时有效期处理，失效后需重新扫码；未实现自动续期。

## 代码与接口

- `AccountIdentity.kt`：统一平台身份、LX 映射和能力声明。
- `ExtendedPlatformApi.kt`：原生平台接口和目录数据解析。
- `QqPlatformApi.kt`：`c.y.qq.com` 搜索、收藏、评论、歌词；`u.y.qq.com` musicu / musics 模块、账号歌单、推荐、vkey。
- `KuwoPlatformApi.kt`：`search.kuwo.cn/r.s`，`m.kuwo.cn/newh5app/wapi/api/www/` 推荐、榜单和歌单；`ncomment.kuwo.cn/com.s` 评论；酷我官网播放路径和歌词。
- `QishuiPlatformApi.kt`：`open.qishui.com` 客户端令牌、`open.douyin.com/api/luna/v1/platform/` 搜索、账号和歌单、推荐；`api.qishui.com/luna/pc/charts/` 榜单；`beta-luna.douyin.com/luna/h5/seo_track` 歌词。
- `ExtendedPlatformLogin.kt`：QQ 二维码、check_sig、OAuth 和音乐服务凭证交换；汽水 OAuth、access code、CSR 和 ticket guard。
- `PlatformWebLoginDialog.kt`：酷我官网操作和会话导入，不拦截密码，不提供脚本桥接。
- `OnlinePlayback.kt`：统一五个平台的跨平台搜索，保留实际曲目资料与歌词来源。

账号凭据继续写入 AndroidKeyStore 加密的 AccountVault，不交给 LX 脚本。
新增原生 HTTP 层限制 HTTPS、精确域名、响应体大小和超时，不自动携带凭据跟随重定向；
网络错误不展示含会话参数的 URL。酷我登录面板关闭和退出账号时清理该官网的会话 Cookie。

协议参考本地 Music 项目已有实现，并对照以下上游维护者源码：
[QQMusicApi](https://github.com/jsososo/QQMusicApi)、
[LX Music Desktop](https://github.com/lyswhut/lx-music-desktop)。
汽水协议沿用 Music 中的实现说明，其协议来源为 GSQZ/qishui-music-api（MIT，2026 sayqz）。

## 验证边界

2026-12-03 在 Android 17 / API 37 隔离模拟器运行：QQ、酷我、汽水公开搜索各返回有效曲目，
三个平台榜单均返回 20 首歌曲；QQ、汽水二维码均可解码。
运行检查包含五平台曲目路由恢复、汽水歌单 ownerId 恢复，以及既有 LX 和真实播放器换源检查。

单元测试覆盖平台映射、QQ 签名参考向量与双搜索通道、喜欢夹请求和数字 ID 删除、
酷我会话检查和推荐歌单分类、汽水双游标与歌曲游标、票据失效、CSR 和请求签名验证、歌词格式转换、
错误响应与跨账号平台校验。具体构建结果见 [Android 验证记录](../android/VALIDATION.md)。

尚未完成：真实账号扫码确认后的完整授权、真实账号歌单完整性、收藏及评论写入的服务端确认、
三平台实际歌曲取址与人工试听、手机安装和后台播放验收。
公开目录响应成功不能证明账号及播放权限正常。
