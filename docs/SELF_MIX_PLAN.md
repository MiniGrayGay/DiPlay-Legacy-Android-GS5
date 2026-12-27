# DiPlay 混音与音量接管计划（feat/self-mix）

- 分支：`feat/self-mix`，基于 dev `adb7ae0`（0.4.6.10）
- 状态：阶段 1（钩子 + 音量条）在 0.4.6.12-alpha2（vc171）上车测过媒体和导航接管，倒车、通话、关开关三项待测；阶段 2 在 0.5.4.3 写完（未编译、未上车），没有单独的 D1 开关，跟着「麦克风常驻」走；阶段 3 未开始
- 0.5.5.9（2026-12-27）：自混播报改为临时抬高车机音量（D4），播报中音量键调导航音量（阶段 3 的主要部分）。未编译、未上车
- 用法：直接改这份文件。标了 **【可改】** 的是设计决定；改完告诉我，我按改后的版本做。

## 1. 目标

1. **DiPlay 混音**：播报和音乐都用媒体流输出，不再申请车机导航音源（27）。车机 DSP 始终处在媒体模式，不切换，所以不会再出现开头偏小、切换时音乐突然变大、播报被推迟、结束后要等恢复这些问题。
2. **音量完全接管**：DiPlay 在运行时，所有音量键（方向盘、面板、旋钮）都由 DiPlay 决定调什么，并由 DiPlay 自己画音量条，不再弹原车音量条。
   - 播报中：调车机真实的导航音量，显示导航音量条。
   - 其他时候：调媒体音量，显示媒体音量条。
3. 混音时，播报增益根据车机当前的导航音量和媒体音量来算。原车设置里的导航音量滑块照样有用。
4. 两项功能都做成开关，可以和现在的「车机导航声道」方式切换对比。

## 2. 已确认的车机事实

| 事实 | 出处 |
|---|---|
| 平台签名、`android.uid.system` 的应用，组件可以声明 `android:process="system"`，在 system_server 里运行。本机的 SettingsProvider、FusedLocation、InputDevices 都这么做 | `extracted/p5/priv-app/*.apk` 的 manifest |
| 所有音量键最后都走到 `PhoneWindowManager.setVolume(step)`，它往 `mHandler` 发消息 19（`MSG_VOLUME_SET_DELAY`，`arg1` 是带正负的步数）。处理时先 `setUnmute()`，再检查倒车状态，然后调 `DspManager.adjustVolume(dir, show, |step|)` | `PhoneWindowManager` 约 1174 行、4684 行、4976 行 |
| `PhoneWindowManager.mHandler` 是普通的 `Handler` 字段（不是 final）；倒车状态在 `mRvcAvmState.state` 里，2 表示倒车 | 同上，333 行、391 行 |
| `doAdjustVolume`：`mNaviState==1` 时调导航音量，否则调当前策略对应的音量；`show=true` 时才发 `callbackVolumeChanged`，原车音量条就是靠这个回调弹出的 | `DspService.java` 1766 行 |
| `setVolumeByFlag(vol, flag)`：flag 0 是媒体（会自动取消静音，并考虑「随车速调音量」SVC 的补偿），flag 2 是导航。不发音量回调，所以不弹原车音量条。原车设置的滑块用的就是这个接口 | `DspService.java` 1623 行 |
| 媒体策略是 0、2、4（`isMediaPolicy`）；策略 3、5、6、8 是通话或语音音量 | `DspService.java` 111 行、1751 行 |
| 监听音量回调的只有 SystemUI（原车音量条）、GaeiSettings（设置页滑块）和框架本身。仪表盘不监听 | dump 的 odex 字符串 |
| DSP 服务名是 `"dsp"`，窗口服务是 `"window"`。在 system_server 里，`ServiceManager.getService` 拿到的就是服务对象本身，可以直接反射 | `ServerThread.java` 414 行 |
| DSP 音量表（档位 → dB）：[-100,-70,-55,-45,-40,-37,-35,-33,-31,-29,-27,-25,-23,-21,-19,-17,-15,-13,-12,-11,-10,-9,-8,-7,-6,-5,-4,-3,-2,-1,0] | `DspService.DSP_VOLUME_TABLE` |
| 媒体模式下，DSP 主音量就是媒体档位，系统音乐流开到最大（0 dB）。导航模式下，DSP 主音量升到第 20 档（−10 dB；媒体档位已经不低于 20 时不动），音乐流压到 9/30，导航流用导航档位 | `DspService.doFadeIn`、`funcNavi2media` |
| `setVolumeByFlag(vol, 0)` 会立刻把档位存成用户的媒体音量（`mPolicyVolumes`、SettingBackup），并解除静音，不能用来临时抬高。原车进导航模式时直接调 `setVolume_native(0, 20, 0)`：不存盘、不解除静音、不发音量回调 | `DspService`（反编译 services.jar，2026-12-27） |
| 媒体静音（`isMediaMute`）= 主声道 `setMute_native(0, true)` + 音乐流 `setSwMediaVol(0)`。静音时原车自己的播报照样出声：`checkMuteAfterChangePolicy` 只打开声道，`isMediaMute` 不变 | 同上 |
| 策略 0 的音源里，10–13（USB）、14/15（短信播报）、22（CarLife）是别的播放器，18 是 DiPlay | `sources_conf.xml` |
| 导航流（5）用 AOSP 扬声器提示音曲线：{1,-29.7},{33,-20.1},{66,-10.2},{100,0}，档位按 /30 换算 | `audio_policy.default.so` 未改动 |

## 3. 设计决定

### D1. 开关 【可改】
| 开关 | 选项 | 默认 |
|---|---|---|
| 导航播报方式 | 车机导航声道（现有方式）/ DiPlay 混音 | 车机导航声道 |
| 音量键由 DiPlay 接管 | 开 / 关 | 开（0.5.0 起） |

两个开关互相独立。只开接管、不开混音时：
- 车机自己处在导航模式（`mNaviState==1`，即 CarPlay 播报占着音源 27，或其他导航软件在播报）时，钩子调导航音量，画 DiPlay 的导航音量条；
- 其他时候照常接管媒体音量，并画 DiPlay 的音量条。

（0.4.6.12-alpha1 上车时导航模式还是交回原车，会弹原车的导航音量条；alpha2 起改为接管。）

### D2. 钩子什么时候接管 【可改】
每次按音量键，钩子按下表从上往下判断：

| 条件 | 处理 |
|---|---|
| 钩子总开关 `persist.sys.diplay.vol_hook` 不为 1 | 交回原车 |
| DiPlay 进程不在（`sys.diplay.vol_pid` 对应的进程不存在，或进程名不是 `com.shihab.diplay`） | 交回原车 |
| 倒车中（`mRvcAvmState.state != 0`） | 交回原车 |
| 车机处在导航模式（`mNaviState == 1`），不论策略 | 导航音量 ± 步数，`setVolumeByFlag(v, 2)`。原车 `doAdjustVolume` 此时也只是 `setSwNaviVol(v)` 并存 `mPolicyVolumes[1]`，和 `setVolumeByFlag(v, 2)` 完全一样 |
| DiPlay 自混的播报正抬着车机音量，且策略为 0（v4 起） | 导航音量 ± 步数，`setVolumeByFlag(v, 2)`，不解除媒体静音，和原车导航模式一样；播报响度马上跟着变 |
| 当前不是媒体策略 0、2、4（通话、语音等；−1「还没有策略」也算，因为 `setVolumeByFlag` 在 −1 时只记数值、不改 DSP） | 交回原车 |
| 其他（媒体） | 媒体音量 ± 步数，`setVolumeByFlag(v, 0)` |

- 接管后，钩子给 DiPlay 发一个广播：`com.shihab.diplay.action.CAR_VOLUME`，附带 `kind=media|navi`、`value`、`step`。DiPlay 收到后画音量条。
- 交回原车就是照原样调用 `original.dispatchMessage(msg)`，行为和没装钩子时完全一样。接管后 DSP 调用失败的那一下也交回原车处理（v3 起；v1、v2 会丢掉）。
- 接管时和原车一样，先 `setUnmute()` 再调音量。DSP 调用放在钩子自己的线程上执行：`setVolumeByFlag` 要拿 `DspService.mLock`，车机做导航→媒体渐变时会持锁约 0.4 s，不让窗口策略线程等。原车的 `DspService.adjustVolume` 是直接调 `doAdjustVolume`，在窗口策略线程上同步等锁（反编译；DSP 的消息 7 没有人发）。
- 按住音量键时的连续调节（消息 5/6）调用的也是 `setVolume(±1)`，同样走消息 19，钩子能接管。
- 开关在「设置 → 高级 → 高级媒体」，关掉后音量键立即交还车机。0.5.0 起三指菜单里不再放。

### D3. 播报窗口（宽限时间未做） 【可改】
- 0.5.5.9 起，播报中按音量键调导航音量已经做了，用的不是下面的属性：钩子 v4 自己知道播报是不是正抬着音量。播报结束后的 800 ms 宽限还没做，结束后立即恢复成调媒体音量。
- 钩子里原来读 `sys.diplay.navi_until` 的代码没有任何地方写它，v3 删掉；做阶段 3 时连同 D2 的判断一起加回。
- 混音模式下，每收到一段有声音的导航数据，DiPlay 就把 `sys.diplay.navi_until` 设成「现在 + 1500 ms」。
- 播报结束放掉时（按现有算法：导航音轨延迟 − 50 ms），改成设成「现在 + 宽限时间」。
- 宽限时间：**800 ms**。播报刚结束时按音量键，调的仍然是导航音量。
- 车机导航声道模式下不需要设这个窗口，DSP 自己会处理。

### D4. 混音时的播报增益 【可改】
```
媒体响度   = DSP[媒体档位]                    （音乐流开到最大，0 dB）
播报目标   = max(DSP[20], DSP[媒体档位]) + 提示音曲线(导航档位) + 微调
```
**2026-12-27 改（0.5.5.9）：调车机音量，不再直接放大播报。** 起因：用户上车听自混播报偏小声。iPhone 给的播报峰值约 −3.3 dBFS，离满幅只剩 1–2 dB，再加 5–9 dB 大部分被限幅吃掉，既不够响，又失真。用户的决定：自混音不切音频模式，但是调音量。

做法：
1. 播报开头，把 DSP 主音量从媒体档位升到够得着目标的最低一档（最高第 20 档），DiPlay 其他声音（音乐、通话、Siri）同时压低同样的 dB，所以只有播报变响。播报自己的增益不超过 0 dB，不经过限幅。
   - 例：媒体 7、导航 16 → 目标 −24.1 dB，主音量 7 → 12 档（+10 dB），其他声音 −10 dB，播报 −1.1 dB。
2. 播完反过来还原。两边都每 20 ms 走一档。DiPlay 压低音乐要约 93 ms 后才听得到，车机调音量立即生效，所以开头先压 DiPlay 再升车机，结尾先降车机再放回 DiPlay，各错开 30 ms：对不齐时音乐只会短暂低几 dB，不会突然变大。
3. 走的是现有的音量钩子（v4，`GuangqiPromptLevel`，在 system_server 里），调 `setVolume_native(0, 档位, 0)`：不存盘，不解除静音，不弹音量条。用户的媒体档位始终没变。
4. 「随车速调音量」打开时，按车机实际在放的档位算。
5. 不会留下抬高的音量：DiPlay 放掉、进程死掉、5 秒没有动静、开始倒车、切到别的策略（来电、收音机等），都马上还原。调 DSP 的接口出错（抛异常或返回负数）也算结束：先还原，再通知 DiPlay 退回放大播报；还原也失败就隔 50 ms、100 ms……再试，最多 8 次（约 5 秒），还不行就留到下一条播报开头先还原，还原不了就不再抬。
6. **车机媒体静音时**（用户定的）：DiPlay 自己把 CarPlay 音乐静掉，主声道只在播报期间打开，播报照样听得到。`isMediaMute` 全程不变，静音图标和 DiPlay 的静音提示都不动，播完仍是静音。播报中按音量键不解除静音，中途解除或打开静音都会跟上。CarPlay 通话不受这个静掉的影响。

抬不了音量时退回放大播报：接管开关关着、更新后还没重启车机（钩子还是旧版）、倒车、正在放别的播放器（USB 音乐、CarLife 等，DiPlay 压不低它们）。
```
播报增益   = 播报目标 − 媒体响度，最多 +12 dB
```
- 退回时的例子：媒体 10、导航 15 → −10 + (−15.0) − (−27) = **+2.0 dB**。媒体 20、导航 15 → **−15 dB**。媒体 5、导航 15 → **+12 dB**。
- 「车机导航模式下，导航也经过 DSP 第 20 档主音量」原来是假设，2026-12-27 反编译 `DspService.doFadeIn` 确认；媒体档位高于 20 时车机不动主音量，所以目标取两者中大的。听感是否一致仍要上车对比。
- 微调先固定为 0 dB。如果实测有固定偏差，再改常数，或者加一个「播报响度微调」滑块。
- 增益大于 0 dB 时加限幅，0.5.5.9 重写：提前 5 ms 看到峰值再平滑压下，释放 30 ms，上限 −0.2 dBFS；增益超过 4 dB 时每 1 dB 再多推 1 dB（最多 5 dB），补回限幅吃掉的响度。11 段 8 kHz 语音（峰值按车上日志调到 −3.3 dBFS）实测平均值，PESQ 满分约 4.55：

  | 想要的增益 | 旧限幅：实际、PESQ | 新限幅：实际、PESQ | 抬车机音量 |
  |---|---|---|---|
  | +4.9 dB（媒体 9） | +4.3 dB，4.22 | +5.3 dB，4.53 | 正好，不失真 |
  | +6.9 dB（媒体 8） | +5.5 dB，4.05 | +7.1 dB，4.48 | 正好，不失真 |
  | +8.9 dB（媒体 7） | +6.2 dB，3.74 | +8.1 dB，4.43 | 正好，不失真 |
  | +12 dB | +7.2 dB，3.47 | +8.7 dB，4.38 | 正好，不失真 |
- 导航档位为 0 时，播报静音，和原车一致。
- 「随车速调音量」(SVC) 打开、又退回放大播报时，播报会跟着一起变响。原车导航模式下播报不受 SVC 影响，这里先接受这个差异。
- 已知差异：播报期间车机自己的提示音（按键音等）也会变响；播报开头如果车机正好在切换音源，会等它切完。
- 媒体档位和导航档位在 DiPlay 启动时读一次（`DspManager.getVolume(0 / 2)`），之后按钩子发来的广播和 `DspManager` 的音量监听更新。

### D5. 混音时的音乐压低 【可改】
- 沿用现有滑块「播报时音乐比播报前低多少 dB」，默认 6 dB。
- 0.5.5.9（2026-12-27）起，车机音量抬高的那几 dB 另外从 DiPlay 的声音里扣掉，叠在这个滑块上面，所以听到的压低仍然只有滑块设的这么多。每 20 ms 一档，不跟着 300/500 ms 渐变。
- 在 DiPlay 里用 `setStereoVolume` 渐变：压低用 **300 ms**，恢复用 **500 ms**，每 20 ms 一步。
- 放掉的时机沿用 0.4.6.10：导航音轨延迟 − 50 ms。混音模式下没有车机切换，播报不用再等，直接播放。

### D6. 输出流
- 混音模式下，导航音轨改用 `STREAM_MUSIC`，播报增益直接乘进 PCM（这样才能放大到 0 dB 以上）。
- 媒体音轨不变。

### D7. DiPlay 音量条 【可改】
- 用悬浮窗显示（`TYPE_SYSTEM_ERROR`，不可触摸、不抢焦点）。DiPlay 是系统 uid，在后台也能显示。
- 位置：屏幕顶部居中，宽度占屏幕 40%。
- 内容：「媒体音量」或「导航音量」加数值 `n/30`。导航用蓝色（和原车一致），媒体用白色。
- 最后一次调节后 1.5 s 自动隐藏。
- 静音键（164）第一版**不接管**，照原车处理。

### D8. 在 system 进程里运行的安全措施
1. **钩子用 Java 写**，不依赖 Kotlin 标准库，并通过 `multidex-config.pro` 放进主 dex。在 system_server 里不执行 `MultiDex.install`。
2. `DiPlayApplication.attachBaseContext` / `onCreate` 先判断当前进程是不是 `system_server`（读 `/proc/self/cmdline`）。如果是，**什么都不做**：不装崩溃处理器、不初始化日志、不恢复悬浮点、不装 MultiDex。
3. 钩子的每个入口都包在 `try/catch (Throwable)` 里，任何一步出错就交回 `original.handleMessage(msg)`。
4. 安装时机：
   - `GuangqiVolumeHookReceiver`（`android:process="system"`，不导出）只收 DiPlay 的显式广播：DiPlay 启动时接管开关开着，或者打开开关时发。
   - 没有开机安装（v3 起）：钩子只在 DiPlay 活着时接管，DiPlay 启动时自己会请求安装。开关关着时，system_server 不加载 DiPlay 的代码。
   - 安装操作 post 到 `PhoneWindowManager` 的 Handler 线程上执行。重复安装时，判断类名和版本号，已经装过就跳过；旧版本就套在旧钩子的 original 外面重新装。
5. 更新 DiPlay 后，system_server 里还是旧钩子，**重启车机才会换成新的**。钩子带版本号，DiPlay 发现装着的版本不一致会写日志提示重启；设置说明里也写明更新后要重启。
6. **随时可以关闭**：
   - 关掉接管开关，DiPlay 会清掉 `sys.diplay.vol_pid`，钩子立即交回原车；
   - 设 `persist.sys.diplay.vol_hook=0` 也一样（远控救急用）。属性名必须以 `persist.sys.` 开头，系统 uid 才有权限写；
   - 重启车机后钩子完全消失。

### D9. 为什么不用工程模式的按键例外
原车有个例外：前台是工程模式按键测试页面时，所有按键直接交给页面（只比较类名）。我们考虑过让 DiPlay 冒用这个类名，最后没用：
- 例外只看顶层 Activity，后台服务做不到；DiPlay 的设置页、对话框也不匹配。
- 它会把**所有**按键交给 DiPlay。HOME、关屏、屏保、地图、设置、AM/FM、语音、通话都要 DiPlay 自己实现，漏掉的在 DiPlay 前台时就失灵。
- 无法再注入回系统：注入的按键同样只按类名判断，会再交回 DiPlay，形成循环。方向盘键本身就是注入的，也没法区分。
- 按键要经过窗口焦点。焦点被别的窗口拿走时，按键会丢。

钩子只处理音量消息 19，其他按键完全不碰，前台后台一样，所以选钩子。

### D10. 常开麦克风（0.4.6.14，alpha3 起默认开）
- 0.5.4.1 起改名「麦克风常驻（实验性）」，默认关，并决定通话音频模式：开着时通话保持 `MODE_NORMAL`，0.5.4 实车测过：整通电话的麦克风和扬声器都留在手机上，车机不收不放（等阶段 2），关着时每通电话切 `MODE_IN_COMMUNICATION`，同 0.4.6。广汽上不再显示「通话时切换到通信音频模式」。
- 起因（2026-11-25 实车，0.4.6.12-alpha2，无线）：Siri 和电话没有麦克风，日志是 `recorder did not start; another app may hold the microphone`。Android 4.4 同时只允许一路录音，原车语音的唤醒词占着；DiPlay 拿着语音键时只发过一次暂停（102）。实测发 102 后约 0.5–1 秒原车放开，发 101 又占上。
- 不开这个开关时：每次开麦克风都重发 102（dev `dc47ccc`）。
- 打开时：CarPlay 会话期间一直开着一路 48 kHz 单声道录音（`StandingMicrophone`），通话和 Siri 从它分数据，没人用时丢掉。抢不到就重发 102、每 0.5 秒重试到拿到为止；读失败会重开，正在进行的通话接着用；录音中每 15 秒再发一次 102，免得原车语音在后面一直重试。
- 录音来源（alpha4 起）用 `VOICE_RECOGNITION`（通话兼容模式开着时用 `MIC`）。原来用 `VOICE_COMMUNICATION`，通话和 Siri 开头有时断 1 秒：`audio.primary.imx6.so` 的 `out_write` 在喇叭输出从休眠启动时，只要录音来源是 7（`VOICE_COMMUNICATION`）就强制录音待机（0x3e36：`active_input->source == 7`）。2026-11-26 实车三次断都发生在输出休眠后，四次没断都是输出还醒着。断流超过 180 ms 时用静音补上，免得后面每个包的时间戳都落后。这台车的 `/system/vendor/etc/audio_effects.conf` 给所有来源挂的是同一套降噪、增益和回声消除。
- 最后手段（alpha3 起）：第一次加 3 次重试（1.5 秒）都被拒，就查 `dumpsys media.audio_flinger` 里正在录音的进程，**不管是谁都结束**（`killApplicationProcess`，system uid 可用，不要 root），150 ms 后抢占；还拿不到就每 10 秒再来一次。原车蓝牙电话由 Parrot 直接驱动麦克风，不经过安卓录音，不会被误伤；`GaeiEcallBcall` 也没有录音代码。只有 DiPlay 自己和 `system_server` 不动（后者结束会让整个系统重启）。alpha2 只结束 `com.tencent.wecarspeech`。
- 放开：会话结束立即放开；关开关时如果正在通话，等这一路结束再放开。放开后恢复原车语音。
- 代价：CarPlay 连着时原车语音助手不能用；一直录音加预处理的 CPU 占用要上车看。
- 没做：Siri 预录、提前于下行包开始上行。

### D11. 收音机、蓝牙音乐时的 Siri（0.4.6.14-alpha3）
- 现象（2026-11-25 实车）：DiPlay 放音乐时 Siri 有声音；收音机时 Siri 麦克风正常、画面有回复，但没有声音。
- 原因（反编译）：DSP 每个策略只放一路输入。0 是安卓输出，2 是收音机，4 是蓝牙音乐；2 和 4 时安卓输出听不到。CarPlay 音乐靠音频焦点（音源 18）拿回策略 0，导航靠音源 27，Siri 什么都没申请。
- 做法：Siri 流打开时，如果策略是 2 或 4，申请 `[CarLife_VR]` 25（策略 3，原车语音助手用的那个，音量是语音/通话音量）。仲裁表里它让收音机和蓝牙音乐暂停，Siri 结束放掉后恢复。每秒再看一次策略（导航播报时是 1，播完会回到 2）。其他策略不申请，和以前一样。
- 不用 `[CarPlay_PHONE]` 28：它是策略 5，`dsp.imx6.so` 里对应蓝牙电话（Parrot）输入。不用音频焦点：会和 CarPlay 音乐共用 18 这条记录，放掉时把音乐的也放了。
- 收音机、蓝牙音乐时的 CarPlay 电话（0.5.1）：和 Siri 同样申请 25。策略 3 是安卓输出，期间申请 27 会被拒，但导航播报仍听得到，只是走语音音量。通话切到手机免提时这一路会关，收音机会先回来。没上车验证。

- 2026-11-26 实车确认：策略 2 → 3 → 2，两次 Siri 都能听到，放开后收音机恢复。
- Siri 结束后 iPhone 会恢复它打断的音乐；音源已被收音机拿走时，这种恢复不再把音源抢回（alpha4，`SiriResumeGuard`）。Siri 前没在放、或之后换了歌的，视为用户要求的，照旧抢回。

### D13. 通话延迟（0.4.6.14-alpha4）
iPhone 在通话开头一次多发约 0.2 秒，原来会一直积到通话结束，播放缓冲长期装满（245–360 ms，另有排队）。现在待播超过 160 ms 时丢掉安静的包，超过 300 ms 时直接丢（`CallPlaybackTrim`，只在广汽、只对通话）。效果要上车听。

### D14. 有线内核网络（TUN，0.4.6.14-alpha4）
2026-11-26 实车：SYN 到了，7000 在监听，但没有应答。VPN 加 `fe80::/10` 路由后，netd 给这些包打 0x3c 标记；内核没有 IPv6 NAT（MASQUERADE 失败），`st_filter_OUTPUT` 拒绝所有带标记的包，计数与打标记的包数相同。临时删掉打标记的规则后连上，音乐和通话都通。改为广汽上不加这条路由，地址自带的 `fe80::/64 dev tunX` 就够。2026-11-26 重启后用 alpha4 自己连上，没动过规则。0.5.0 起「有线网络」默认选 TUN，可改回 lwIP。

### D12. 车机自检（0.4.6.14-alpha3）
在「设置 → 诊断」里点「车机自检」，约 2 分钟，走的就是会话里用的那些类。没连 CarPlay 跑一次（能测结束占用者、原车语音恢复、TUN 授权），连上再跑一次（能测 Siri、有线上行）。会切到收音机、按一次音量加减。提示音用麦克风听，车机的回声消除可能把它消掉，那时在屏幕上问听没听到。报告在 `files/logs/self-test.log`（alpha4 起保留最近 6 次，页面也显示之前两次），也在导出的诊断报告里。远程启动：`am start -n com.shihab.diplay/com.shilapi.xcertplay.CarSelfTestActivity --ez run true`。不测：通话、听感音量、TUN 真正连接、倒车。

## 4. 实现步骤

### 阶段 1：钩子 + 音量条（不动混音）
1. `DiPlayApplication`：判断 system 进程并跳过初始化（D8.2）。
2. `GuangqiVolumeHook.java`：
   - 用反射拿到 `WindowManagerService.mPolicy` → `PhoneWindowManager.mHandler`，换成包装 Handler；
   - 用反射调用 `DspService` 的 `mPolicy`、`mNaviState`、`getVolumeByFlag`、`setVolumeByFlag`；
   - 实现 D2 的判断规则；
   - 发 `CAR_VOLUME` 广播。
3. `GuangqiVolumeHookReceiver` 加进 manifest（`process="system"`），并加主 dex 的保留规则。
4. DiPlay 进程这边：
   - 开关打开时设置 `sys.diplay.vol_pid`；
   - 发广播触发安装；
   - 接收 `CAR_VOLUME` 并画音量条（D7）。
5. 设置页加「音量键由 DiPlay 接管」开关。
6. 单元测试：D2 的判断规则抽成纯函数来测。反射部分用假对象测「找不到字段就交回原车」。

→ 打包 0.4.6.11-selfmix.1 上车测：钩子是否装上、媒体音量能不能调、是否不弹原车条、DiPlay 的条是否显示、倒车和通话时是否交回原车。

#### 上车结果（2026-11-24，0.4.6.12-alpha2，vc171）
| 场景 | 结果 |
|---|---|
| 开机后钩子安装 | ✅ DiPlay 启动时装上 v2；约 45 s 后 `BOOT_COMPLETED` 到达，打出 `already installed v2 (boot)`。从 v1 升到 v2 要重启一次 |
| 平时放音乐按音量键 | ✅ `step ±1 → media N`，DSP `change media vol … ret: 0`；没有 `doAdjustVolume` 和 `callbackVolumeChanged`，只出现 DiPlay 的白色媒体条，声音跟着变 |
| 导航播报时按音量键（`mNaviState == 1`） | ✅ 两次播报按 9 下，导航音量 15→18、19→16；DSP 只有 `getVolumeByFlag/setVolumeByFlag flag 2`，只出现 DiPlay 的蓝色导航条，声音跟着变。`setUnmute` 打出的 `cannot unmute media during calling/vr/navi` 和原车一样，不是错误 |
| 导航和媒体模式来回切换 | ✅ 两分钟内切换约 7 次，都正常切回，没有报错 |
| 三指菜单「重启车机」短按（`svc power reboot`） | ✅ 车机自己开机回来 |
| 按住 3 秒（`setprop sys.powerctl reboot`） | 待测 |
| 倒车、通话时交回原车 | 待测 |
| 在设置里关掉接管开关后立即恢复原车 | 待测 |

「重启车机」按钮只为测试方便，0.5.0 合回 dev 时已去掉。

### 阶段 2：DiPlay 混音
0.5.4.3 的做法（和下面原计划不同的地方）：
- 不加 D1 开关。连接开始时「麦克风常驻」开着，这次连接就自混；关着完全照旧申请 27。
- 媒体和导航档位在每段播报开头读一次（`DspManager.getVolume(0 / 2)`），不接音量监听；播报中调音量从下一段起生效（0.5.5.9 起，播报中按音量键马上生效）。
- D3 的播报窗口没做（钩子没有读它的代码）。
- 收音机、蓝牙音乐时（DSP 策略 2/4）安卓的声音听不到，混音无效：这段播报改拿语音音源 25（同 Siri），收音机暂停，增益 0 dB，等 DSP 离开 2/4 再放，最多等 1.2 秒。
- 通话下行也改走 `STREAM_MUSIC`（麦克风开着时通话不切通信模式，0.5.4 实车语音通话流放不出来）。
- 代码：`GuangqiSelfMix`（纯函数和限幅，单测）、`GuangqiGuidanceMix`（运行逻辑）；0.5.5.9 加上 `CarPromptLevel`、`GuangqiPromptLevelClient`（DiPlay 这头）和 `GuangqiPromptLevel`（system_server 那头，单测）。

原计划：
1. 设置页加「导航播报方式」开关（D1）。
2. 混音模式下：`GuangqiNavigationSource` 不申请音源 27，闸门直接打开，改为设置播报窗口（D3）。
3. 导航音轨改用 `STREAM_MUSIC`，PCM 乘增益并做限幅（D4、D6）。
4. 媒体音轨做软件压低和恢复渐变（D5）。
5. 增益计算抽成纯函数，单元测试覆盖 D4 里的几个例子和限幅。

→ 打包 0.4.6.11-selfmix.2 上车测：和车机导航声道模式对比播报响度、音乐压低、恢复的感受。

### 阶段 3：播报中调导航音量
0.5.5.9 做了：播报中按键调导航音量、画导航条、播报响度马上更新（钩子 v4，要重启车机一次）。没做：播报结束后 800 ms 的宽限。

原计划：
1. 给钩子加上 D3 的播报窗口（升版本，需重启车机），窗口生效时改调导航音量，DiPlay 画导航条，混音增益立即更新。
2. 上车测：播报中按方向盘 ± 和转旋钮，导航音量是否变化、原车设置里的导航滑块是否同步、播报结束后 800 ms 内按键是否仍调导航。

测完合回 dev，版本号按规则顺延。

## 5. 日志
都写进 `diplay.log`，方便上车核对：
- `volume hook: installed vN on PhoneWindowManager.mHandler` / `install failed: …`
- `volume hook: step +2 → media 12` / `→ navi 16` / `pass to car (reason)`
- 抬了车机音量：`guidance mix: media 7 (-33 dB) navi 16 (-14.1 dB): car level 7 → 12 (-23 dB), other sound -10 dB, gain -1.1 dB`，播完 `guidance mix: car level back to 7`
- 静音时上一行结尾多 `; car media muted, music silent and open for the prompt`，播完多 `, mute closed`
- 退回放大播报：`guidance mix: media 7 (-33 dB) navi 16 (-14.1 dB): car level not raised (volume hook not ready), gain +8.9 dB and +4.9 dB into the limiter`
- 音频统计行多 `raise/cutDb=+x.x/-y.y`：播报实际变响多少、限幅最多压了多少。抬车机音量时应是 `-1.1/0.0` 这样，后一个数为 0
- `volume hook: step +1 → navi 17 (DiPlay guidance)`：播报中按了音量键
- `guidance mix: music -6 dB fade 300ms` / `restore 500ms`

## 6. 风险与回退
| 风险 | 后果 | 对策 |
|---|---|---|
| 钩子代码在 system_server 里抛出未捕获的异常 | 系统软重启（UI 重启几十秒），重启后钩子消失 | D8.3 全部 try/catch；安装前先检查所有反射目标都存在 |
| DiPlay 卡死但进程还在 | 音量照样被调，只是不显示音量条 | 钩子直接调 DSP，不依赖 DiPlay 回应 |
| 播报目标响度的假设不对 | 混音模式下播报偏响或偏轻 | 日志记录计算过程，按实测改常数或加微调滑块 |
| 播报中途 DiPlay 死掉或卡住，车机音量停在高处 | 车机声音变大 | system_server 那头监听进程死亡，5 秒没动静也还原；接口出错会重试还原（D4） |
| 抬车机音量和压低 DiPlay 声音对不齐 | 播报头尾音乐短暂变轻，单条播报最多约 4 dB | 固定让 DiPlay 先压、后放，只会变轻；上车听，再调 `RAISE_SLACK_MILLIS` |
| 原车设置页开着时调音量 | 设置页滑块不实时跟着动 | 接受。重新进入设置页就会正确 |

## 7. 待你确认
1. D3 播报结束后的宽限时间还要不要，800 ms 合适吗？
2. D7 音量条的位置、样式、显示时长。
3. 静音键第一版不接管，可以吗？
4. 两个开关的默认值（现在都设为原车行为）。
