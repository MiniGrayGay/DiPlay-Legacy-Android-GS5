# TODO

2026-12-12 代码梳理（基于 dev 4b982bae）里还没做的 P2 条目。编号沿用那份清单；位置是 0.5.3.4 的 dev 上的文件和大致行号，改动后会漂移，动手前重新定位。

做过的：P0/P1 第 1–8、10–12、30、31 条（0.5.3.3），P2 第 9、13、18、20、28 条和第 27 条里的热点密码按字节校验（0.5.3.4）。

## 能编译、上车测试以后再做

- **16. 每个音频包约 10 次分配**：`shared/.../airplay/AudioStream.kt:116-158`（copyOf / copyOfRange / `wire.copyOf(RTP_HEADER_LEN) + payload`），`shared/.../media/AndroidMediaSink.kt:3072-3092`（`rtp.copyOfRange(12, ...)`），`drainCodec` 每次 `MediaCodec.BufferInfo()`（音频 `:3171`，视频 `:2130`）。建议传 offset/length、复用 BufferInfo。i.MX6 上 GC 可能造成卡顿，收益可能明显；但会碰到解密路径，也是上游最常改的音频代码，要能编译并上车听过再动。0.5.3.5 起报告里每 30 秒有一条 `Memory:`（含 GC 次数），导出时还附 Dalvik GC 记录，可以先看 GC 频率再决定做不做。
- **19. 每个音频包都抢 sink 的锁**：`AndroidMediaSink.kt:1201-1215`，`onAudioRtp` 每包调 `@Synchronized audioRenderer()`。建议先无锁查 `audioRenderers`，命中且 format 相同直接返回，没命中再进锁。收益小、改动也小，和第 16 条一起在能测的时候做。

## 还在从上游 cherry-pick 期间不做

上游仓库转私有后这里仍在挑选合入上游改动，拆文件会让之后的 cherry-pick 全部冲突。

- **21. `CarPlayController.kt` 拆分**（`shared/.../orchestration/`，约 4520 行）：MFi 启动、无线（`runWireless` 约 750 行）、热点、蓝牙选择、有线 USB、runStack/openNcm/配对、VPN、诊断。
- **22. `CarPlayHostActivity.kt` 拆分**（`common/...`，约 5150 行）：RuntimeConfig、倒车、仪表、宿主菜单/安全区、会话装配、视频布局、重连重试（可抽成纯逻辑 ReconnectPolicy 便于单测）、`CarPlayBackgroundSession` 独立成文件。
- **23. `AndroidMediaSink.kt` 拆分**（约 3560 行）：AudioFocusCoordinator、视频所有权、音频分发、通话模式、VideoDecoder、AudioRenderer。
- **24. `DiPlayActivity.kt` 的 `allSettingsSections`（约 660 行）按分类拆 builder；`AirPlayPersistence.kt` 有 192 处 `getSharedPreferences`，按领域拆 store。**

## 收益低，或会增加 cherry-pick 冲突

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

## 已修但还要在车上验证

- 第 28 条：广汽车机上不再注册其他车机的 19 个倒车广播。挂倒挡再退出，确认 CarPlay 画面照常恢复。
- 第 9、13、18、20 条和密码校验：都还没在 Android 上编译过（云端装不了 SDK，Actions 跑不了）。
