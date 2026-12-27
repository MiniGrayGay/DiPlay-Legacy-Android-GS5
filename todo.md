# TODO

## 2026-12-27 实车日志（0.5.5.6，有线，约 75 分钟）

日志里没有崩溃，内存占用平稳，视频和音频几乎不丢包。下面按建议顺序排。第 1、2、7 条按当晚 0.5.5.8 那趟（18:34–19:19，有线）的日志补充过。

### 0.5.5.9 上车验证：自混播报调车机音量

前提：「麦克风常驻」和「音量键由 DiPlay 接管」都开着；装好后打开一次 DiPlay，**再重启车机一次**，`diplay.log` 里要有 `volume hook: installed v4`（还是 v3 就是没重启，播报会退回放大）。设计见 `docs/SELF_MIX_PLAN.md` D4。

- [ ] **播报响度**：放着音乐，媒体 7–8、导航 16，听一段播报。应比 0.5.5.8 明显更响、不发紧；音乐只按「导航播报时音乐压低」变轻，开头和结尾不能突然变大。日志：`car level 7 → 12`，播完 `car level back to 7`；统计行 `raise/cutDb=` 后一个数是 0.0。
- [ ] **播完还原**：播完后音乐和播报前一样响，车机设置里的媒体音量没变。
- [ ] **播报中按音量键**：只弹 DiPlay 的蓝色导航条，播报马上变响或变轻，音乐不变；播完再按调的是媒体。
- [ ] **静音时播报**：按静音后等一段播报，应只听到播报、没有音乐，播完仍静音，不弹静音提示。日志有 `car media muted` 和 `mute closed`。
- [ ] **通话中播报**：对方声音不能变大。
- [ ] **播报中倒车、断开 CarPlay**：音量马上回到原来的档位。
- [ ] **收音机、USB 音乐**：收音机和以前一样；放 USB 音乐时日志是 `car level not raised (car source 10 is playing)`，USB 音乐不能变大。

### 0.5.5.8 上车验证

- [ ] **仪表合成比例**：装好后打开一次 DiPlay，再重启车机。仪表停在导航 tab 时中控是否变顺（`persist.sys.ratio` 从 2 改为 5，每 6 帧丢 1 帧），仪表每秒约 4 次更新能否接受。
- [ ] **有线起步**：旧版 6 次连接有 3 次约 8 秒后断开重连。日志里 `ncm phone sends but accepts no bulk-out yet` 后面跟着 `ncm first bulk-out completed`，说明改对了；等满 25 秒仍失败，要另找原因。

- [ ] **日夜跟随车灯**：原来订阅类型 13（近光、远光），这台车从不发送。改为类型 27（示廓灯），原厂调暗屏幕用的就是它：2026-12-27 15:28:46 开灯、15:32:50 关灯，系统都有记录。验证：开灯后 CarPlay 变深色，关灯后变浅色；日志里应有 `headlights on` 或 `headlights off`。注意以前读不到时一直是深色，改好后白天不开灯会变成浅色。

### 待修

- [ ] **1. 内存回收卡住有线收包和视频解码**：导航时约每秒一次 `GC_CONCURRENT`，每次约 107 ms。回收期间剩余内存约 40 ms 就用完，之后要新建内存的线程都得等它结束。0.5.5.8 那趟 logcat 有详细记录的几段里共 558 次回收，USB 收包线程 `ncm-ipv6-in` 等了 533 次（中位 68 ms，最长 203 ms），视频解码线程等了 495 次。
  - **后果**：安卓 4.4 走同步 `bulkTransfer`，读完一次才发起下一次，没有排队的读取。收包线程停多久，iPhone 就等多久；数据不丢，但会晚到。18:56–18:59 约 8% 的时间收不了数据。
  - **第一步，有线收包**：`Ipv6NcmBridge.runNcmToTun()` 用的是 `ncm.recv()`，每个包复制一份（约 755 包/秒），`parseIpv6View()` 还要再建对象和 MAC 数组。改用 `NcmUsbBridge.recvInto()`（`LwipNcmBridge` 已经在用），普通 TCP 包直接从接收缓冲写进 TUN，不新建内存；邻居发现、mDNS 和开头几个包的诊断仍走原来的路，包的先后顺序不能变。
  - **第二步，视频解密**：`NativeChaCha.open()` 本来就在原数组里解密，最后 `data.copyOf(plaintextLength)` 又复制一份，改成返回长度或直接用原数组。`ScreenStream.readFully()` 每帧新建缓冲，之后再考虑复用。只做第一步不够，解码线程仍会被卡。
  - 视频每个字节现在复制 3 次（NCM 收包、`readFully`、解密），前后两次可以去掉，按这趟码率估算分配量少三成多。下面第 16、19 条（音频包分配、抢锁）一起做。
  - 画面停顿和码率的相关性（0.79）比和收包线程被卡的相关性（0.64）更高，所以改完不会全消失，少多少要实车看。“剩余内存用完就等”是对照 cm-11.0 的 Dalvik 源码推的，和日志时间对得上，没核对车机自己的系统。
  - 比较前后效果看 logcat 里 `ncm-ipv6-in` 线程的 `WAIT_FOR_CONCURRENT_GC` 次数和时长、`GC_CONCURRENT` 次数，以及 `Memory:` 的 `freedKb`（0.5.5.6 约 140 MB / 30 秒）。`Memory:` 的 `gc=` 只有 0–3，远少于 logcat 里的实际次数，不能用，顺便查清它漏计了什么。
- [ ] **2. 提示音晚约 0.3 秒出声**：自混音模式下，有 logcat 的 23 条提示音每条都在 `play()` 后约 0.3 秒出现 `AudioTrack ... disabled due to previous underrun, restarting`。不是内存回收造成的，也没有丢声音：安卓 4.4 上新启动的 AudioTrack 要等整个缓冲装满才开始放（对照 cm-11.0 的 AudioFlinger 源码），而 8 kHz 提示音的缓冲是 512 ms，写到 128 ms 就 `play()` 了。改 `MediaAudioBuffer.plan()`：API 19 上提示音的缓冲缩到约 200 ms，装满再开始放。
- [ ] **3. 听收音机时提示音晚出声、丢开头**：自混音模式下，车机从收音机切到提示音要等约 1.2 秒，超过 `MAX_SYNC_BACKLOG_MS`（600 ms），3 条提示音开头被裁掉约 40–80 ms。`guidanceWaitsForCar` 只看 `guidanceSource`，自混音时为空，所以没用上 3 秒的 `MAX_HELD_GUIDANCE_MS`。让自混音等待车机切换时也用这个上限。
- [ ] **4. logcat 写得太多**：DiPlay 约占导出的 logcat 的三分之一，较早的记录因此更快被轮转掉。主要是 iAP2 逐参数跟踪（`Iap2FrameFormatter`），正式包里应默认关闭；其次是每次 `sendBroadcast` 都带出的 `ContextImpl` 警告。
- [ ] **5. 重复的转向广播**：仪表服务收到的 577 条里，205 条与上一条内容相同。`GuidanceSender` 比较的是原始数据，应改为比较实际发出的字段。影响很小。

### 其他声音问题

- [ ] **6. 提示音采样率每次连接不同**：114 条里 56 条是 8 kHz，58 条是 44.1 kHz，同一次连接内固定。8 kHz 音质像电话。先对比两种连接的音频格式协商，并记下当时用的导航 App。
- [ ] **7. 通话接通后约 0.8 秒没出声**：12-22 和 12-27 共 7 通电话，每通开头都停 0.67–0.83 秒，恢复时还会丢掉一段（最近一通约 0.85 秒）。原因和第 2 条一样：通话缓冲 371 ms，要装满才出声；`CallPlaybackTrim` 在播放位置还没动时就开始丢包，缓冲一直装不满。改法：缓冲同样缩到约 200 ms，播放位置第一次动之前不丢包。和第 2 条一起改。

### 不做

- 频繁开关仪表画面通道（`blockClusterDisplay`）：0.5.5.7 试过后撤掉。仪表每合成一次，中控照样让出一轮。
- 改 `libsurfaceflinger.so` 让两块屏各自合成：能彻底不丢帧，但改坏可能黑屏或开不了机。0.5.5.8 的效果不够再考虑。

## 2026-12-12 代码梳理

基于 dev 4b982bae，还没做的 P2 条目。编号沿用那份清单；位置是 0.5.3.4 的 dev 上的文件和大致行号，改动后会漂移，动手前重新定位。

做过的：P0/P1 第 1–8、10–12、30、31 条（0.5.3.3），P2 第 9、13、18、20、28 条和第 27 条里的热点密码按字节校验（0.5.3.4）。

### 能编译、上车测试以后再做

- **16. 每个音频包约 10 次分配**：`shared/.../airplay/AudioStream.kt:116-158`（copyOf / copyOfRange / `wire.copyOf(RTP_HEADER_LEN) + payload`），`shared/.../media/AndroidMediaSink.kt:3072-3092`（`rtp.copyOfRange(12, ...)`），`drainCodec` 每次 `MediaCodec.BufferInfo()`（音频 `:3171`，视频 `:2130`）。建议传 offset/length、复用 BufferInfo。i.MX6 上 GC 可能造成卡顿，收益可能明显；但会碰到解密路径，也是上游最常改的音频代码，要能编译并上车听过再动。0.5.3.5 起报告里每 30 秒有一条 `Memory:`（含 GC 次数），导出时还附 Dalvik GC 记录，可以先看 GC 频率再决定做不做。2026-12-27 实测约每秒一次，见上面第 1 条，值得做。
- **19. 每个音频包都抢 sink 的锁**：`AndroidMediaSink.kt:1201-1215`，`onAudioRtp` 每包调 `@Synchronized audioRenderer()`。建议先无锁查 `audioRenderers`，命中且 format 相同直接返回，没命中再进锁。收益小、改动也小，和第 16 条一起在能测的时候做。

### 还在从上游 cherry-pick 期间不做

上游仓库转私有后这里仍在挑选合入上游改动，拆文件会让之后的 cherry-pick 全部冲突。

- **21. `CarPlayController.kt` 拆分**（`shared/.../orchestration/`，约 4520 行）：MFi 启动、无线（`runWireless` 约 750 行）、热点、蓝牙选择、有线 USB、runStack/openNcm/配对、VPN、诊断。
- **22. `CarPlayHostActivity.kt` 拆分**（`common/...`，约 5150 行）：RuntimeConfig、倒车、仪表、宿主菜单/安全区、会话装配、视频布局、重连重试（可抽成纯逻辑 ReconnectPolicy 便于单测）、`CarPlayBackgroundSession` 独立成文件。
- **23. `AndroidMediaSink.kt` 拆分**（约 3560 行）：AudioFocusCoordinator、视频所有权、音频分发、通话模式、VideoDecoder、AudioRenderer。
- **24. `DiPlayActivity.kt` 的 `allSettingsSections`（约 660 行）按分类拆 builder；`AirPlayPersistence.kt` 有 192 处 `getSharedPreferences`，按领域拆 store。**

### 收益低，或会增加 cherry-pick 冲突

- **14. AAC 回退靠字符串判断阶段**：`AndroidMediaSink.kt:2497`（`diagnosticStage.startsWith("decoder-")`）、软件回退 `:2683-2712`。失败日志重复，状态机没有测试。现在能用，属于写法调整。
- **15. init 里把 this 注册进全局表**：`AndroidMediaSink.kt:1236`（`init { registerActiveSink(this) }`）、`:1273-1320`。用的是 WeakReference，close 会移除，目前不泄漏；只是以后在它下面加字段会读到未初始化值。建议由创建方显式注册。
- **17. USBMUX 和 TLS 缓冲二次方拷贝**：`shared/.../transport/UsbMuxFrameBuffer.kt:21`（`bytes += transfer`）、`:92`（每取一帧 copyOfRange 剩余全部）；`TlsDuplexChannel.kt:373`（append 每次重建数组）、wrap/unwrap 每次 `ByteBuffer.allocate`（`:246`、`:270`）。控制通道流量低，只有 iAP2 传大封面时才明显。
- **25. HOSTAPD 整条路径不可达**：`common/.../AirPlayPersistence.kt:830` `loadRootHotspotEnabled` 写死 false，`HostapdHotspotManager` / `HostapdConfig` 和两处 UI 都走不到；`:539-541` 注释说回落 MANUAL，实际回落 WIFI_P2P。**要不要永久禁用 HOSTAPD 由维护者决定**，定了再删并改 AGENTS.md，没定之前不删。
- **26. 其他死代码**：`shared/.../iap2/message/Iap2LaneGuidance.kt`、`CarPlayController.zoomDashboardMap`（`:768`）、`AirPlayPersistence.saveMfiTarget`（`:509`）、`saveNavigationStreamType`（`:310`）只有测试在用。删掉会碰到上游可能还在改的地方。
- **27. 重复代码（不含已修的密码校验）**：
  - 蓝牙已连接设备查询两套：`CarPlayController.kt:3990-4036`（超时 3 s）和 `DiPlayActivity.kt:3299-3335`（超时 600 ms）。
  - 热点模式标签两份且 MANUAL 用了不同字符串：`CarPlayHostActivity.kt:2368-2374`（`manual_hotspot`）和 `DiPlayActivity.kt:2127-2140`（`built_in_car_hotspot`）。
  - 热点校验手写一份：`CarPlayHostActivity.kt:2324-2366` 和 `ManualHotspotValidation`、`CarPlayRuntimeConfig` 的 require 各管一部分。
  合并会动到上游的设置页和控制器。
- **29. 注释乱码 "鈥?"**：`CarPlayController.kt:395`、`:1426`、`:1430`、`:1473`、`:3522`。只是注释，改了会和上游这几行冲突。

### 已修但还要在车上验证

- 第 28 条：广汽车机上不再注册其他车机的 19 个倒车广播。挂倒挡再退出，确认 CarPlay 画面照常恢复。
- 第 9、13、18、20 条和密码校验：都还没在 Android 上编译过（云端装不了 SDK，Actions 跑不了）。
