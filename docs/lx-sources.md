# 洛雪 LX 音源插件

入口：我的 → 设置 → 洛雪音源插件。可从本地 UTF-8 `.js` 文件或 HTTP(S) 链接导入，
保存多个脚本，分别启停；管理页仅显示网易云（wy）、酷狗（kg）的首选音源选项。
0.13.2 以 `v0.12.11-lx.1` 为源码基准，取消 QQ、酷我、汽水的管理页选项与能力摘要名称。
原版本的脚本声明、播放取址与自动跨平台候选逻辑保持不变。
导入时在独立脚本进程中验证初始化，成功后才替换已有插件；失败保留原插件与选择。
不内置第三方音源脚本或固定测试音频。

## 播放顺序

歌曲目录与播放地址独立：原歌单的歌曲身份保留，由当前音源选择决定如何取播放地址。

| 首选 | 同平台尝试顺序 |
| --- | --- |
| 某个 LX 脚本 | 该脚本 → 其他启用且声明支持的平台脚本 → 内置接口 |
| 内置接口 | 内置接口 → 其他启用且声明支持的平台脚本 |

网易云、酷狗复用现有账号播放接口；QQ、酷我提供公开接口路径，实际可播范围受服务端权限限制。
汽水仅尝试声明 `qs` 的脚本。标准 LX 的咪咕 `mg` 与汽水 `qs` 不同，不会互相映射。
现有账号和歌单页面仍为网易云、酷狗；本次新增的另外三个平台用于跨平台目录搜索和播放候选，
没有新增这些平台的账号登录与歌单管理页面。

同平台取址、下载或解码失败，继续尝试当前歌曲剩余音源。中断后换源尝试恢复进度。
只有播放器报告已开始播放，才保存成功音源为对应平台的新首选；播放请求期间的手动选择优先。
试听片段不作为完整歌曲成功，继续尝试其他候选。

同平台音源耗尽后，才并行搜索其他四个平台，按歌曲标题筛选并排序。
每个平台最多保留三个候选，全部同版本候选优先于替代版本。
同版本要求歌手一致、版本标记一致、双方都有时长且相差不超过 6 秒；缺少时长按替代版本处理。
同版本沿用进度；替代版本从头播放，界面显示实际标题、歌手、封面及切换提示。
歌词只从实际曲目的平台读取；没有可靠来源时留空，不沿用另一录音的歌词。
没有音频指纹校验，元数据匹配不能保证同一录音。

所有候选耗尽后提示错误：登录问题停止自动跳歌，连续三首权益问题停止，普通连续失败最多跳过八首。
已开播会重置连续失败计数；队列重复遇到同一失败歌曲也会停止。暂停、切歌和停止会取消旧请求，
旧请求结果不会覆盖新歌曲。播放器准备超过 25 秒仍未开播时尝试下一个音源。

## 运行环境

按 [LX 移动版协议](https://lxmusic.toside.cn/mobile/custom-source) 实现以下接口：

- `globalThis.lx`、`env = mobile`、`version`、`currentScriptInfo`。
- `on(EVENT_NAMES.request, handler)`、`send(EVENT_NAMES.inited, {sources})`，异步 `musicUrl` 返回值。
- `lx.request`：GET/POST 等 HTTP 方法、自定义请求头、body、form、文本字段 formData、timeout、binary 与取消函数；
  回调为 `(err, response, body)`，自动尝试 JSON 解码。
- `utils.buffer`：UTF-8、hex、base64；`utils.crypto`：MD5、随机字节、AES-CBC/ECB、RSA-OAEP；zlib 压缩解压。
- Promise、async/await、定时器由设备 WebView 的 JavaScript 引擎提供，需要可正常使用的系统 WebView。

这不是完整 Node.js 环境。没有 `require`、文件访问、平台登录凭据或云存储密钥接口。
脚本只能通过受限的 HTTP/工具桥接调用本机能力；WebView 的直接网络、导航、文件和 content 访问禁用。
独立进程用于隔离脚本挂起，25 秒超时会终止脚本进程，播放进程继续运行。
单个脚本和 HTTP 响应上限 2 MB，最多保存 20 个插件；音源地址不永久缓存。
脚本自身的 `updateAlert` 不会自动安装代码；更新通过用户保存的导入地址管理。
不保证兼容所有桌面插件、依赖未实现 API 的脚本、未来 LX 扩展或依赖额外平台字段的私有插件。

Android 使用现有 Kotlin/Media3 播放，不引入 Rust 引擎。Android 8.1 及以上的在线音频使用
128 MB 上限的磁盘 LRU 缓存，缓冲目标约 512 KB；真实起播条件还受 Media3 的时间阈值及编码格式影响。
Android 7.0–8.0 的旧 MediaPlayer 路径沿用系统缓冲行为。
插件音质根据用户设置向下选择脚本声明支持的档位，不把请求档位当作实际码率或格式。

## 更新

启用启动更新后，每个应用进程启动检查一次 GitHub 原始地址及 `gh-proxy.org/raw.githubusercontent.com/` 地址。
手动刷新检查所有通过链接导入的插件；本地文件需要重新导入。
新脚本下载、初始化和持久化全部成功后，迁移原来的启用状态和各平台选择，失败继续使用旧版本。
不接受脚本自行指定的任意更新地址。

## 验证命令

Windows 中文目录需要给 Gradle 参数加引号：

```powershell
.\gradlew.bat --offline '-Pandroid.overridePathCheck=true' testDebugUnitTest lintDebug assembleDebug
```

设备测试使用独立包名，避免影响正常安装：

```powershell
.\gradlew.bat '-Pandroid.overridePathCheck=true' '-PapplicationId=com.qiuyuxc.tingyu.lxvalidation' assembleDebug assembleDebugAndroidTest
adb install -r build/outputs/apk/debug/Tingyu-debug.apk
adb install -r build/outputs/apk/androidTest/debug/Tingyu-debug-androidTest.apk
adb shell am instrument -w com.qiuyuxc.tingyu.lxvalidation.test/com.qiuyuxc.tingyu.LxPluginInstrumentation
```

传入 `-e script /data/local/tmp/example.js` 可额外验证用户提供的示例脚本初始化。
测试覆盖真实 WebView、Promise、网络桥、工具方法、错误导入、候选顺序、手动选择保护、
解码失败后的同歌曲换源、进度恢复，以及死循环终止后重新启动脚本进程。
单元测试覆盖同平台耗尽后才搜索、同版本优先、音质能力、跳歌阈值和取消。
外部平台接口和第三方脚本服务会变化，自动测试通过不代表所有远程歌曲均可播放。
