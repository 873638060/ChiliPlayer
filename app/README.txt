轻椒音乐 / ChiliPlayer 0.8.16（49）已发布
Rust 默认计算上一首、手动下一首和自然续播的目标曲目。Kotlin 管理 Android 界面、音频焦点、BASS 调用、曲尾条件和存档。24 个自有 Android 业务类已全部迁至 Kotlin，app/src 内没有 Java 源文件。厂商 BASS 接口、构建生成的资源类及独立测试仍使用 Java。
长按「设置与日志」里的「运行日志」标题，可选「Rust 选曲（默认）」或「Rust 对照（诊断）」，下次启动播放服务生效。旧的单次试用随默认策略持续生效。以前明确选择仅用 Java、仅用 Kotlin 或对照的用户会进入诊断模式，仍调用 Rust 校验，但不采用其结果。
正式安装包 dist/ChiliPlayer-0.8.16.apk 共 1,697,941 字节，SHA256 为 f71490903195d876726559eac70c28c6e542533082ddbe217374ac685c01260f。沿用原签名、包名和 Android 6 最低版本。
GitHub 已设为 Latest，公开下载的 APK 和 SHA256 文件均已与本地核对。发布说明与下载见 https://github.com/873638060/ChiliPlayer/releases/tag/v0.8.16
Android 17 ARM64 手机和 Android 6 ARMv7 模拟器均从 0.8.15 覆盖升级，安装包回读摘要一致。两端都记录了默认策略下实际采用 Rust 的上一首、手动下一首和自动续播。进程重启后保持默认策略，手机恢复至第三首静音样本的 1,505 毫秒，模拟器恢复至《宏愿》的 3,909 毫秒。
25 项 Rust 测试、298 项 Android 离线回归（含仓库内 120 项）和 26 项桌面 JNI 联测通过。ARMv7 模拟器从 APK 加载 Rust 库，核对 12,601 组导航输入。
队列超过 8,192 首、结果未就绪或已过期时，Kotlin 立即选曲。原生库异常或结果不一致时，本次服务停用 Rust。实体车机、真实 U 盘拔插、突然断电、长时运行和听感仍待验证。
本地验证记录见 build/review-0.8.16/验证报告.md。

轻椒音乐 / ChiliPlayer 0.8.15（48）开发记录
过渡包已将自有 Android 业务层改为 Kotlin。
开发包 dist/ChiliPlayer-0.8.15.apk 共 1,693,845 字节，SHA256 为 30d17c4c2a86074b5c13bb317d23e0cb6819f1816165c66195341dd7d242af6e。原签名和 14 个原生库与 0.8.14 相同。
Android 17 ARM64 手机和 Android 6 ARMv7 模拟器均从 0.8.14 覆盖升级，安装文件摘要一致。手机一次试用期间手动切歌和自然续播均使用 Rust，3 首静音样本有 PCM 回调。重启恢复到第三首 5,595 毫秒，策略回到 Kotlin 选曲、Rust 对照。模拟器恢复《宏愿》至 189,000 毫秒。23 项 Rust 测试、298 项离线回归（含仓库内 120 项）及 20 项桌面 JNI 联测通过。未验证实体车机和听感。

轻椒音乐 / ChiliPlayer 0.8.14（47）开发记录
本版处理队列恢复时的播放指令，阻止已关闭服务改写存档，将进度损坏与队列损坏分开处理。保留原有 Rust 试用入口，默认仍由 Java 选曲。

开发包 dist/ChiliPlayer-0.8.14.apk 共 1,640,514 字节，SHA256 为 38c508778879c69a6ebf637f30da9d76a40f6f6ca04f270f61b5ff01bf04687f。原签名、ZIP 对齐及 14 个原生库核对通过。正式版保持 0.8.7。
Android 6 ARMv7 模拟器从 0.8.13 覆盖安装，恢复 197,036 毫秒暂停进度。两首 FLAC 产生 PCM 回调。手动及自然续播均记录使用 Rust，重启后恢复默认。
Android 17 ARM64 手机从 0.8.12 覆盖升级，安装包摘要一致。7 首静音队列中前三首都有 PCM 回调，手动和自动切歌均采用 Rust 结果。重启恢复默认，读回暂停进度 6,370 毫秒。
23 项 Rust 测试、288 项 Android 离线回归（含仓库内 110 项）和 20 项桌面 JNI 联测通过。复跑方法见 app/rust/README.md。验证记录见 build/review-0.8.14/验证报告.md。实体车机、听感、真实 U 盘拔插、断电及长稳待验证。

轻椒音乐 / ChiliPlayer 0.8.13（46）开发记录
默认由 Java 选曲、Rust 后台对照。在设置与日志中长按“运行日志”标题，选择下一次服务试用 Rust 下一首，或持续仅用 Java。保存后不改变当前服务。试用要求 Rust 结果已就绪且通过核对，否则沿用 Java 选曲。播放和存档由 Java 统一处理。

开发包 dist/ChiliPlayer-0.8.13.apk 共 1,640,514 字节，SHA256 为 2dc179fb75589d8c96535869070be0be8c3385ef2e99a74148b0cecf9a21699d。原签名、ZIP 对齐和 ARM32、ARM64 的 14 个原生库已核对。正式版保持 0.8.7。
23 项 Rust 测试、246 项 Android 离线回归通过。仓库内可用 pwsh -NoProfile -File app/tests/robolectric/run.ps1 复跑其中 68 项。先运行 ./app/rust/build.ps1 -HostTests，再给回归脚本加 -Native，独立运行 20 项桌面 JNI 联测。
本地 build/review-0.8.13/验证报告.md 记录队列重建、超限及异常回退结果。ADB 无在线设备，本版尚未安装，手机及 Android 6 ARM32 车机的真实播放、U 盘拔插、断电、性能、长稳和听感待验证。

轻椒音乐 / ChiliPlayer 0.8.12（45）开发记录
修复曲尾、定位、音频焦点与关机挂载重试之间的时序问题。JNI 协议 4 新增曲尾处理对照。Java 继续控制播放和存档。

开发包 dist/ChiliPlayer-0.8.12.apk 共 1,636,418 字节，SHA256 为 a0a8b77b08e6b6e2122c2f9daa6da2f9d04c748be026388bad35df896b544c3c。沿用原签名，支持 ARM32 和 ARM64。未发布新版 Release。
本地 build/review-0.8.12/ 保留签名、14 个库、API 23 接口、23 项 Rust 测试、9,216 组曲尾判断与队列对照记录。
234 项 Android 离线回归通过，其中仓库内 56 项可用 pwsh -NoProfile -File app/tests/robolectric/run.ps1 独立复跑。

Android 17 ARM64 手机从 0.8.11 覆盖升级，暂停位置差 7 毫秒。连续播放 113 次请求均有首个 PCM 回调，含 112 次自动续播。临近曲尾暂停、恢复和连续定位通过核对。模拟的关机和挂载时序不能代替车机验证。详见本地 build/review-0.8.12/device/实机测试报告.md。尚待实测 Android 6 ARM32 车机、U 盘拔插、断电、整夜播放和听感。

0.8.11（44）开发记录
后台 JNI 调用期间若进程退出，同一版本后续启动将跳过 Rust 队列对照，Java 继续控制播放和存档。详见 rust/README.md。

本地开发包 dist/ChiliPlayer-0.8.11.apk 共 1,632,322 字节，SHA256 为 8eda7392b10bb6269bf6a8b3b91418217ee7046db35d5a3f70b8cd08115f0d54。原签名、v1/v2/v3、ZIP 对齐及 14 个原生库核验通过。未发布新版 Release。
本地 build/review-0.8.11/ 保留 19 项 Rust 测试、202 项 Android 离线回归、桌面 JNI 8 轮队列测试、隔离进程中断和双架构 API 23 接口核验。独立运行其中 24 项时，使用已有的本版 APK 和配套 Java 类，在仓库根目录执行 pwsh -NoProfile -File app/tests/robolectric/run.ps1。

Android 17 ARM64 手机从 0.8.10 覆盖升级，暂停位置差 5 毫秒。播放时强停后重启，估算回退 2.26 秒。六首静音样本后台采样 605.7 秒，循环起播至暂停共 39 次请求，均记录到 PCM 输出。测试结束后已清理样本及授权。本地报告见 build/review-0.8.11/device/实机测试报告.md。Android 6 ARM32 车机、断电、整夜运行和听感待测。

0.8.10（43）开发记录
Rust JNI 协议 3 加入随机跨轮及整批重排的独立对照。Java 控制实际播放和存档。故障测试与对照边界见 rust/README.md。

开发包 dist/ChiliPlayer-0.8.10.apk 共 1,632,322 字节，SHA256 为 3c1b96bb3b9869db534ee4a0c468a1430fbf61ab6278d712ddd91277423fda05。原签名、ZIP 对齐与 14 个原生库核验通过。未发布新版 Release。
本地 build/review-0.8.10/ 保留 19 项 Rust 测试、198 项 Android 离线回归、6,301 组 JNI 预览、5,331 组变更、318 组重排、60 组输入拒绝和 3 类故障测试记录。

Android 17 ARM64 手机从 0.8.9 覆盖升级，7 首随机队列、跨轮预告和插播顺序通过核对。14 类操作均记录过对照成功。证据见本地 build/review-0.8.10/device/实机测试报告.md。未验证 Android 6 ARM32 车机、长时间播放和听感。

0.8.9（42）开发记录
新增已移除目录的持久读取授权清理。曲库和播放队列仍在引用时保留读取权限。
Rust JNI 协议 2 对照队列操作前后状态，Java 继续负责播放和写入存档。验证方法和边界见 rust/README.md。
开发包 dist/ChiliPlayer-0.8.9.apk 共 1,632,322 字节，SHA256 为 5d7e81727fbf5f690d948081fcfdac99578016505077c7539102d6de9d8aef41。原签名、ZIP 对齐及 14 个原生库已核验，未发布新版 Release。
本地 build/review-0.8.9/ 保留 15 项 Rust 测试、6,301 组 JNI 预览、5,331 组单步变更、26 组输入拒绝及 194 项 Android 离线回归记录。

Android 17 ARM64 手机从 0.8.8 覆盖升级。两首 FLAC 短时实播，9 类队列操作记录对照一致，目录授权立即释放和延后释放均通过。详见本地 build/review-0.8.9/device/实机测试报告.md。未验证 Android 6 ARM32 车机、长时间播放或听感。

0.8.8（41）开发记录
Rust 队列对照的工具链、验证方式和后续迁移条件见 rust/README.md。
开发包 dist/ChiliPlayer-0.8.8.apk 共 1,607,746 字节，SHA256 为 660ccd96d8bf8c8c80112cb1cea6d4cb3503c14c8e20c5d02bb958378308384e。
11 项 Rust 测试、6,301 组桌面 JNI 对照和 178 项 Android 离线回归通过。已核验原签名、ZIP 对齐与 14 个原生库。证据在本地 build/review-0.8.8/。未发布新版 Release。
Android 17 ARM64 手机已从 0.8.7 覆盖升级。7 首随机队列顺序一致，单曲循环、自然续播、连续切歌、插播、移出队列与重启恢复通过定向测试。三次启动均记录 Rust 队列预览一致，四种格式的静音样本共 18 次播放请求均产生 PCM 输出。
实机记录见本地 build/review-0.8.8/device/实机测试报告.md。未验证音质、长时间播放、Android 6 ARM32 车机和实际性能收益。

正式版 0.8.7
当前唯一活动源码目录：app/。统一ARM32＋ARM64，无独立系统/软解版本线。

安装包与校验文件见 https://github.com/873638060/ChiliPlayer/releases/tag/v0.8.7。
ChiliPlayer-0.8.7.apk 共 1,316,699 字节，SHA256 为 f94179fcbe116f10584754169a79989748b3cd87a7ee66ef0a121218d3d9142a。
播放页顶栏按钮对称内收，支持查看随机播放顺序、音频规格与 ReplayGain 展示、歌词点击跳转和可开关的封面氛围底色。曲库支持定位当前播放，迷你播放条支持滑动切歌。
0.8.7 / 40 沿用包名 car.salt.player 和原证书，Android 6.0/API 23 起，支持 ARM32 和 ARM64。
Robolectric 离线回归 168 项通过，v1/v2/v3 签名、ZIP 对齐和 12 个原生库已核验。0.8.7 尚未安装到真实手机或车机，顶栏触控、横竖屏切换和车机操作待实测。
发布详情与最新验证状态见 ../更新日志.md 和 ../README.md；编译前必须重读这些文件及 version.json，并检查 dist 最新正式 APK 实际版本，不能依据旧聊天版本编译。版本规则见 VERSIONING.txt。

构建
在项目根目录运行app/build.ps1，输出dist/ChiliPlayer-<版本号>.apk。
构建使用 Android SDK Platform 36、Build Tools 35.0.0、Android Studio JBR、Kotlin 编译器及 Rust Android 工具链。独立 Kotlin 编译器可用 KOTLIN_HOME 指定。入口为 app/build.ps1，详见 app/rust/README.md。
默认签名文件build/chiliplayer/signing.p12；本机首次构建会从保留的build/car/signing.p12复制原证书。
也可通过app/build.ps1 -SigningKey <原证书路径>指定。缺少原证书或证书不匹配会停止构建，不自动生成新证书。
源码包不含签名私钥。原生库与许可证位于native/、licenses/、assets/licenses/NOTICE.txt；这不是纯开源二进制成品。

测试（仅专用模拟器，会写入测试账号/曲库/队列）
先构建主应用，再运行app/tests/build.ps1。
启动app/tests/qa_server.py，设置NEWSALT_QA_PORT=18066；adb reverse tcp:18053 tcp:18066。
安装主APK与app/tests/test.apk。
完整播放：am instrument -w car.salt.unifiedprobe/car.salt.player.Probe。
重启主应用后用-e restore true；额外定位/网络验证用-e extra true。
焦点/暂停/触控/生命周期：am instrument -w car.salt.unifiedprobe/car.salt.player.AuditProbe。
通用逻辑：am instrument -w -e audit true car.salt.unifiedprobe/car.salt.player.SystemMergeProbe。
同一入口用-e scopeBefore true测试范围，用-e uiAudit true生成明暗截图。
拉取中断：-e cachePhase fetch，强制停止主应用后用-e cachePhase afterFetch。
覆盖升级：先安装原0.3.7.5，以UpgradeProbe执行-e phase seed；覆盖安装新版后执行-e phase verify，再强制停止后执行-e phase restart。
运行 am instrument -w -r 可读取原始返回码，成功为 INSTRUMENTATION_CODE: -1。
覆盖升级测试可通过 -e version <版本名> -e code <升级序号> 指定每个阶段预期版本。

0.5.2 统一蓝灰昼夜主题、曲库工具栏与播放键层级，并为双语歌词增加字号层级和静态渐变背景。Android 6 / 9 离线回归共通过 15 项，记录位于 ../build/review-0.5.2/offline-ui.log，两种尺寸的渲染截图位于 ../build/review-0.5.2/screens/。设备测试源码已编译。ADB 服务启动失败，覆盖升级、实际音频播放和车机帧耗时仍待验证。
0.5.1 历史离线界面回归记录位于 ../build/review-0.5.1/offline-ui.log。
0.5.0 验证记录：../build/review-0.5.0/。0.4.0 历史验证：tests/verification-0.4.0/。
0.5.3 修复系统媒体通知和媒体会话缺少封面。Android 6 / 9 / 13 的离线封面测试 14 项通过，原有界面回归 15 项通过。测试记录见 ../build/review-0.5.3/artwork-tests.log 和 ../build/review-0.5.3/offline-ui.log。ADB 服务启动失败，设备安装、实际音频播放和车机通知面板显示仍待真机确认。
当前 0.5.3 APK SHA256：a3e17d30b21cd43c172c40fa659bd395de6427b6796840ea8c9e42bb4b3bb057
GitHub v0.5.3 已发布，提交 fdb55c6。APK 和源码 ZIP 的公开附件校验结果见 ../build/github-release-0.5.3/published.json。

0.4.1 新增目录扫描回归：car.salt.unifiedprobe/car.salt.player.FolderProbe，仅创建独立测试目录，不重写账号和曲库。已在 Android 6 ARM32 模拟器通过。


0.4.2 修正播放页封面信息独立垂直居中；先科 C2 1280×720 截图核对通过，中心 y=380，见 ../更新日志.md。


0.4.3 遥控回归入口：car.salt.unifiedprobe/car.salt.player.RemoteProbe，只能在专用模拟器运行（会更改测试队列及内存曲库）。新布局与遥控操作见 ../更新日志.md。


0.4.4 将纯图标按钮焦点统一为正圆；构建、原签名和先科 C2 明暗主题视觉验证通过。本轮未重跑模拟器/完整播放回归，参见更新日志。

0.4.5 删除组件许可中的未使用组件说明；构建和先科 C2 许可弹窗核对通过，未重跑播放回归。

0.4.5 已发布：https://github.com/873638060/ChiliPlayer/releases/tag/v0.4.5；线上 main 源码提交 adfb6d1，APK 与源码附件 SHA256 已核对。

0.5.0 修复旧曲库标题、双语歌词、列表焦点和未知长度网络流。TitleUiProbe 在专用模拟器写入旧测试曲库，验证升级修复和歌词显示。RemoteProbe 使用 -e benchmark true 校对排序结果并输出两组耗时。本次跳过 C2 真机。
