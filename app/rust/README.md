# 轻椒音乐 Rust 队列核心

## 当前边界

0.8.8（41）使用 Java 和 Rust 做队列对照。Android 的 `Deck` 持有真实队列，负责播放决策、音频焦点和唯一的存档写入。BASS、原生 View、存储授权和旧数据格式保持沿用。

| 模块 | 当前职责 |
|---|---|
| [player-core](player-core/src/lib.rs) | 无 Android 依赖。按原列表索引计算当前顺序位置、手动下一首、自然续播。乱序轮次结束时兼容 Java 的字符串哈希和随机数规则 |
| [队列模型](player-core/src/queue.rs) | 在 Rust 测试中覆盖存档重建、插播、删除、切换模式、历史和跨轮操作。应用暂未将变更权限移交给此模型 |
| [player-jni](player-jni/src/lib.rs) | 协议版本 1。通过 JNI 读取只读整数数组，返回三个整数。拒绝长度不符、重复索引、非法模式或越界输入 |
| [RustBridge](../src/car/salt/player/RustBridge.java) | 使用后台线程比对结果。连续切换时只保留最新待处理快照。缺库、协议错误或发现差异时停用本次服务的对照 |

Java 只在队列修订号或长度发生变化时重建顺序数组。索引、模式或插播状态变化时复用该数组。歌曲文件、标题、账号、音频数据和 Android 对象不会传入 Rust。以零为起点的源索引与播放顺序位置需分开处理，空队列的三个返回值都为 -1。

## Windows 构建和测试

在仓库根目录运行。已验证 Rust 1.89.0、Windows GNU 主机工具链、Android NDK r25c 和 Android Studio JBR。SDK、JDK 和签名要求见 [应用说明](../README.txt)。Rust 工作区的 Cargo.lock 固定 JNI 接口依赖，首次构建需从 crates.io 获取。

```powershell
rustup target add armv7-linux-androideabi aarch64-linux-android
$env:ANDROID_NDK_HOME = 'C:\Android\Sdk\ndk\25.2.9519653'
./app/rust/build.ps1 -HostTests
./app/rust/build.ps1
```

示例 NDK 路径需与本机安装位置一致。脚本也支持 ANDROID_NDK_ROOT 或仅存放于本机的 `build/toolchain/ndk.path`。如在 `build/toolchain/` 下提供独立的 cargo、rustup 目录，脚本会优先使用，执行结束后恢复原进程环境。

- 主机验证运行纯 Rust 测试，并通过桌面 JVM 加载实际动态库。使用固定随机输入检查 6,301 组预览，额外覆盖非法输入、协议握手和故意制造的不一致。
- Android 构建为 API 23 的 armeabi-v7a 和 arm64-v8a 输出动态库，校验 ELF 机器类型及两个 JNI 导出。正式打包入口仍为 `app/build.ps1`，会调用此处的构建脚本。
- 以上两类测试分别验证主机调用与 Android 产物结构。仍需确认设备实际加载、音频输出和持续运行表现。

## 设备核对和后续切换条件

1. 用测试队列验证空列表、短列表、整库随机、跨轮、单曲循环、插播、删除当前曲与连续快速切歌。核对实际歌曲与队列位置，检查重启后顺序和进度。
2. 查看运行日志中的“Rust 队列预览一致”。这条消息仅表示本服务首次非空对照通过。检查有无后续“不一致”“协议不匹配”或“对照不可用”。不要在真实设备运行会重写账号或曲库的全量测试。
3. 下一步对同一操作序列逐次比较 Java 和 Rust 的完整队列、历史及待插播列表。ARM32、ARM64 设备验证、升级与回退演练完成后，再评估移交队列控制权。
4. Rust 与 Java 的分工稳定后，再选一个独立界面进行 Kotlin 试验。对比包体、冷启动、内存、切歌延迟和维护成本后决定是否扩展。
