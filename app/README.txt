轻椒音乐 / ChiliPlayer 0.7.2
当前唯一活动源码目录：app/。统一ARM32＋ARM64，无独立系统/软解版本线。

安装包见 https://github.com/873638060/ChiliPlayer/releases/tag/v0.7.2，1,251,026 字节，Android 6.0/API 23 起。
SHA256 6ea764b250f2fdd9a308da035e876705674c37e46ac4b6722e17007f91d28ccb。
车机熄火或 U 盘卸载时暂停并保留当前进度，拦截本地流提前中断误切下一首；同存储卷优先复用已验证可用的读取通道。
悬浮播放胶囊默认关闭，可在“设置与日志 → 播放”开启并通过系统授权。切到其他应用后，胶囊提供可拖动的圆形封面、播放／暂停和下一首。
Robolectric 离线回归 91 项通过，含 12 项新增卸载/关机/提前中断与卷级路由用例及既有 79 项回归。设备测试 APK 已编译。
0.7.2 / 32 与原版同包名 car.salt.player、同证书，v1/v2/v3 和 ZIP 对齐已核验。ADB 服务启动失败，车机覆盖安装及熄火/U 盘卸载保进度待真机验证。
旧car.salt.soft实验包是另一应用，其数据不会自动迁入；历史源码与交付物已移到 ../_archive/2026-11-27/，详见该目录的清理清单。
发布详情与最新验证状态见 ../更新日志.md 和 ../README.md；编译前必须重读这些文件及 version.json，并检查 dist 最新正式 APK 实际版本，不能依据旧聊天版本编译。版本规则见 VERSIONING.txt。

构建
在项目根目录运行app/build.ps1，输出dist/ChiliPlayer-<版本号>.apk。
工具链沿用Android SDK platform36/build-tools35.0.0与Android Studio JBR；其他机器按实际安装位置修改脚本路径。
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
