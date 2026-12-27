# TODO

## 2026-12-27 实车日志（0.5.5.6，有线，约 75 分钟）

日志里没有崩溃，内存占用平稳，视频和音频几乎不丢包。下面按建议顺序排。

### 0.5.5.8 上车验证

- [ ] **仪表合成比例**：装好后打开一次 DiPlay，再重启车机。仪表停在导航 tab 时中控是否变顺（`persist.sys.ratio` 从 2 改为 5，每 6 帧丢 1 帧），仪表每秒约 4 次更新能否接受。
- [ ] **有线起步**：旧版 6 次连接有 3 次约 8 秒后断开重连。日志里 `ncm phone sends but accepts no bulk-out yet` 后面跟着 `ncm first bulk-out completed`，说明改对了；等满 25 秒仍失败，要另找原因。

- [ ] **日夜跟随车灯**（已改，还没打包）：原来订阅类型 13（近光、远光），这台车从不发送。改为类型 27（示廓灯），原厂调暗屏幕用的就是它：2026-12-27 15:28:46 开灯、15:32:50 关灯，系统都有记录。验证：开灯后 CarPlay 变深色，关灯后变浅色；日志里应有 `headlights on` 或 `headlights off`。注意以前读不到时一直是深色，改好后白天不开灯会变成浅色。

### 待修

- [ ] **1. 内存回收太频繁**：导航时约每秒一次 `GC_CONCURRENT`，每次约 120 ms；抓到的约 8 分钟里，各线程共 1942 次等待回收，中位 67 ms，最长 380 ms。分配量随视频码率走：约 8 Mbps（1 MB/s）时每秒分配约 5 MB。推测是视频数据从 NCM、TCP、解密到解码之间反复复制，代码还没核对。先找出每帧复制了几次，再复用缓冲。下面第 16、19 条（音频包分配、抢锁）一起做。
  - 比较前后效果看 `Memory:` 的 `freedKb`（现在约 140 MB / 30 秒）或 logcat 的 `GC_CONCURRENT`。`Memory:` 的 `gc=` 只有 0–3，远少于 logcat 里的实际次数，不能用，顺便查清它漏计了什么。
- [ ] **2. 提示音开头断供**：自混音模式下，有 logcat 的 11 条提示音每条都在开始后约 0.4 秒出现 `AudioTrack ... disabled due to previous underrun, restarting`。其中 6 条之前，音频线程正好在等内存回收。先做第 1 条再看；没消失就查 8 kHz 提示音的起播缓冲（现在 128 ms，而到包间隔常有 100 ms 左右）。
- [ ] **3. 听收音机时提示音晚出声、丢开头**：自混音模式下，车机从收音机切到提示音要等约 1.2 秒，超过 `MAX_SYNC_BACKLOG_MS`（600 ms），3 条提示音开头被裁掉约 40–80 ms。`guidanceWaitsForCar` 只看 `guidanceSource`，自混音时为空，所以没用上 3 秒的 `MAX_HELD_GUIDANCE_MS`。让自混音等待车机切换时也用这个上限。
- [ ] **4. logcat 写得太多**：DiPlay 约占导出的 logcat 的三分之一，较早的记录因此更快被轮转掉。主要是 iAP2 逐参数跟踪（`Iap2FrameFormatter`），正式包里应默认关闭；其次是每次 `sendBroadcast` 都带出的 `ContextImpl` 警告。
- [ ] **5. 重复的转向广播**：仪表服务收到的 577 条里，205 条与上一条内容相同。`GuidanceSender` 比较的是原始数据，应改为比较实际发出的字段。影响很小。

### 原因未明

- [ ] **6. 提示音采样率每次连接不同**：114 条里 56 条是 8 kHz，58 条是 44.1 kHz，同一次连接内固定。8 kHz 音质像电话。先对比两种连接的音频格式协商，并记下当时用的导航 App。
- [ ] **7. 通话接通后约 0.8 秒没出声**：`call output not consuming`，恢复时丢弃了约 0.6 秒积压。只有一次通话的记录，需要更多样本。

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
