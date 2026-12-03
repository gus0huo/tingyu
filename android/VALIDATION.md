# 听屿 Android 验证记录

## 2026-12-03 · 0.13.0 五平台接入测试版

新增 QQ、酷我、汽水账号和目录入口，保留网易云、酷狗概念版与 LX 同平台优先换源流程。
平台之间尚未实现全部功能对齐，详见 [平台能力说明](../docs/android-platforms.md)。

| 检查 | 结果 |
| --- | --- |
| 单元测试 | 272 项通过，0 失败、0 错误、0 跳过；新增 20 项平台协议、权限、分页和签名检查 |
| Debug Lint | app 115 Warning / 8 Hint，无 Error / Fatal；lintDebug 通过 |
| 构建 | testDebugUnitTest、lintDebug、assembleDebug、assembleDebugAndroidTest 通过 |
| 设备检查 | Android 17 / API 37 模拟器，最终 APK 22 项运行检查通过，包括 LX 和真实引擎换源夹具 |
| 公开搜索 | QQ 30 首、酷我 30 首、汽水 20 首有效目录结果；酷我返回的 HTML 空格已清理 |
| 榜单 | QQ、酷我、汽水各读取 20 首曲目 |
| 二维码 | QQ 和汽水返回可解码的二维码图片；没有代用户确认登录 |
| 包名与版本 | com.qiuyuxc.tingyu.opensource，0.13.0 / versionCode 29；Debug 测试签名 |
| 签名 | APK 验证通过，与上一份 0.12.11-LX Debug APK 的证书 SHA-256 相同 |

首先使用独立包名验证，再确认模拟器没有正式包后安装最终 APK，重新完成上述设备检查。
检查结束后移除本次安装的应用与测试包，并关闭本次启动的模拟器。未连接用户手机。
实际产物与 SHA-256 见 [validation/0.13.0.json](validation/0.13.0.json)。
日志：`build/lx-validation/platform-final.log`、`platform-final-device.log`。

尚未验收真实账号授权、歌单完整性、收藏及评论写入、平台真实歌曲取址和人工试听。
酷我仅接入账号推荐歌单，未接入自建、收藏和喜欢列表；汽水未接入专用喜欢列表、收藏写入和评论。
新增平台会员状态保持未知。此包作为测试版交付，不作为三平台全功能完成的证明。

## 2026-12-02 · LX 插件与自动换源开发验证

本次为源码功能开发，版本仍为 0.12.11，未提交或发布正式版本。
实现与兼容范围见 [LX 音源说明](../docs/lx-sources.md)。

| 检查 | 结果 |
| --- | --- |
| 单元测试 | 252 项通过，0 失败、0 错误；包含新增 11 项插件与播放回退检查 |
| Debug Lint | app 115 Warning / 8 Hint，无 Error / Fatal；lrcview 无阻断错误 |
| 编译与构建 | Kotlin 编译、assembleDebug、assembleDebugAndroidTest 通过 |
| Android 17 / API 37 模拟器 | 独立验证包名 com.qiuyuxc.tingyu.lxvalidation，17 项运行检查通过 |
| 用户示例脚本 | fish_music 1.9.0 在真实 WebView 中初始化成功，声明 kw / wy / kg / tx / mg；未声明 qs |
| 真实播放器换源 | 首源返回无效音频，Media3 解码失败后自动换到同平台备用源；开播后保存成功音源为首选 |
| 中断恢复 | 注入播放器错误回调后换到下一个音源，恢复到约 4 秒进度；未依赖远程歌曲服务 |
| 脚本可靠性 | Promise 取址、原生 HTTP 回调、UTF-8/MD5/随机字节、错误导入不破坏原库、手动选择优先、禁用过滤、死循环超时与后续进程重启通过 |
| 回退策略 | 单元测试验证当前平台耗尽才并行搜索其他四个平台、同版本先于替代版本、取消后不继续请求、连续失败跳歌上限 |

验证使用本地 HTTP 音频夹具，没有对五个平台的真实账号、所有远程目录接口或示例脚本的真实歌曲取址逐项验收。
跨平台排名使用构造的歌曲资料验证；模拟器检查属于引擎播放状态验证，没有进行人工试听。
脚本源码仅留在被忽略的构建验证目录，没有内置到应用资源。
构建与设备日志位于 `android/build/lx-validation/complete-check.log` 和 `device-check.log`。
本次启动的模拟器和独立验证安装包在检查结束后清理，未连接手机。

## 0.12.11 恢复现有密钥页

2026-11-17，复用完整版 `SettingsPage.securitySettings` 的分组卡片、当前密钥、
并排复制与重新生成按钮、「高级」折叠、统一导入弹窗及旧凭据复制。
入口恢复到“我的 → 设置 → 音乐与文件 → 加密与密钥”，曲库与云端菜单打开同一页面。
`CloudKeyRing` 与 `ChunkSealKeys` 复用原实现；读取路径共用密钥环，兼容上一版已导入的凭据。

本版已经维护者确认发布。本次按要求直接出包，未运行单元测试、回归测试、Lint、
播放诊断或设备界面检查；发布提交跳过重复的 GitHub 自动检查。
出包使用 `assembleRelease -x lintVitalRelease`，版本为 0.12.11 / versionCode 28。
签名与包体记录见 [validation/0.12.11.json](validation/0.12.11.json)。
下方 0.12.10 的测试和播放结果属于上一版，不作为本次重新验证的结果。

## 0.12.10 加密音乐读取与播放

2026-11-17，修复公开版导出时遗漏加密音乐读取与播放链路的问题。
本地扫描识别 ChunkSeal V1/V2 的 `.cseal` 与旧 `.ncmx`，缺少凭据时仍保留歌曲并提示导入。
设置新增随机密钥和口令导入，保留原始密码文本及已导入凭据。
云端音乐菜单提供播放入口，HTTP、S3 和 OpenList 按需读取音频块。
解密数据接入已有 Media3 浮点音频配置，沿用响度处理；切歌、停止和失败释放底层文件，
拖动时允许读取器重新打开。云端历史保存对应来源，连接变更后提示重新打开文件列表。

| 检查 | 结果 |
| --- | --- |
| 单元测试 | 241 项通过，无失败、错误或跳过；原有 218 项及新增 23 项 |
| 格式向量 | ChunkSeal V1 三组、V2 四组及独立 Python 生成的旧 NCMX 一组，完整音频与元数据一致 |
| 读取与凭据 | 跨块读取、短尾块、EOF、损坏块不改写目标缓冲区、截断文件、类型隔离、原始密码文本、源释放与关闭正在进行的读取通过 |
| 云端后端 | 本机服务验证 HTTP、S3、OpenList 的加密文件列表与按块播放；打开操作结束后继续读取及取消网络请求通过 |
| Lint | app Debug Lint 106 Warning / 7 Hint，lrcview 4 Warning，无 Error / Fatal；Release Lint Vital 通过 |
| 构建与签名 | assembleRelease 通过；com.qiuyuxc.tingyu.opensource，0.12.10 / versionCode 27，沿用原发布签名 |
| 包体 | ZIP CRC、16 KB 原生库对齐、10 张密度图标和 17 份内置许可核对通过 |
| 正式 APK 实际读取 | 独立 Android 进程加载签名 APK，完整读回 167,293,911 字节的旧 `.cseal` 试听文件，音频 SHA-256 与原样本一致；Media3 读取器重新打开、末尾拖动及 FLAC 识别通过 |

包体结果见 [validation/0.12.10.json](validation/0.12.10.json)，实际读取结果见
[validation/encrypted-playback-0.12.10.json](validation/encrypted-playback-0.12.10.json)。
复验工具为 [tools/run-encrypted-playback-smoke.py](tools/run-encrypted-playback-smoke.py)。

APK SHA-256：`9c642934ad3800b0341395ef7880cff13adb6a14acb050a56cfd64b53852704e`。
本轮没有输出音频或进行应用窗口交互，也未连接真实云存储账号。
整首帧提取的诊断尝试被系统终止，未计为成功；完成的 APK 检查范围为完整认证读取、
读取器关闭后的重新打开、末尾拖动与 FLAC 格式识别。实际试听与界面验收留待安装后完成。

## 0.12.9 云端文件与上传

2026-11-16，新增 S3、OpenList 和 HTTP 存储连接、云端文件列表与上传入口。
曲库可打开云端目录并刷新列表；本地歌曲菜单可直接上传，系统文件选择器支持多选。
上传保留原始内容和文件名，显示进度与逐项结果，遇到同名文件提示改名后上传。
关闭上传面板会取消当前任务并清理临时副本，连续上传的面板回调按批次隔离。

2026-11-17，收尾检查修复 OpenList 对空格文件名的编码和上传失败响应的处理。
HTTP 和 OpenList 上传增加禁止覆盖的请求条件；取消操作会断开正在等待响应的连接，
分页结束后释放已关闭的连接。ChunkSeal 的 GPLv3 集成授权限定到听屿的具体仓库，
关于页与内置许可同步引用听屿和协议来源。正式包从最终源码重新构建、签名和核对。

| 检查 | 结果 |
| --- | --- |
| 单元测试 | 218 项通过，无失败、错误或跳过；其中 FileStorageTest 16 项 |
| 后端专项 | AWS 签名示例、S3 分页与原始字节上传、HTTP 清单及空文件、OpenList 分页、空格与加号文件名、服务端失败响应、条件写入和取消等待通过 |
| Lint | app Debug Lint 103 Warning / 4 Hint，lrcview 4 Warning，无 Error / Fatal；Release Lint Vital 通过 |
| 构建 | assembleDebug、assembleRelease 通过 |
| 包名与版本 | com.qiuyuxc.tingyu.opensource，0.12.9 / versionCode 26 |
| 正式包核对 | 沿用原签名；ZIP CRC、16 KB 原生库对齐、10 张密度图标和 17 份许可核对通过 |
| 源码与文案 | README、关于页与发布检查同步更新；源码导出按文件集合与哈希核对 |

本轮使用本机 HTTP 服务验证后端协议和文件上传，未连接真实云存储或进行真机交互验收。
包体验证与自动检查结果见 [validation/0.12.9.json](validation/0.12.9.json)。

## 0.12.8 验证

- 本地与在线播放共用浮点音频链路，读取已有 FLAC 的响度资料。
- 关于页补齐 ChunkSeal 项目致谢、版权声明、GPLv3 集成授权与上游 AGPLv3 原文。
- 项目保持 GPL-3.0-only，原有第三方署名与许可保留。
- 正式包沿用原签名；应用 ID 为 com.qiuyuxc.tingyu.opensource，versionCode 为 25。
- 本机按维护者要求未运行回归或额外 Lint；核对构建、签名、包名与内置许可。

详细包体验证见 [validation/0.12.8.json](validation/0.12.8.json)。
