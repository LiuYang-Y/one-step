# One Step 项目开发与优化进度归档

> **归档时间**：2026-12-31（`v2.0.0` / `versionCode = 6`）  
> **实测验证机型**：OnePlus Ace 5 Pro（`PKR110 - 17`，ColorOS / Android 15+）  
> **构建与测试基线**：`:app:assembleDebug`、`:hosting:testDebugUnitTest`、`:app:testDebugUnitTest` 全量通过

---

## 1. 项目定位与当前核心设计红线

**One Step** 是一个基于 `Shizuku`（免 Root 受信任 `VirtualDisplay`）的 Android 多窗工作区应用，包含 `:app`（工作区 UI、手势、中转匣与设置）与 `:hosting`（受信任虚拟屏生命周期、Binder 触控/按键注入、任务栈防逃逸守卫、无线调试自动配对）两个模块。

在多轮架构演进与真机实测后，当前已确立以下 **6 条核心工程约束**：

1. **不替换系统默认桌面**：保持普通独立 App + `CornerQuickTriggerService` 侧边浮条向内滑动呼出的轻量形态。
2. **免 Root（Shizuku）一等公民**：所有多窗、输入注入、任务移动能力均在 Shizuku（UID 2000）权限下闭环运行；Root 仅作为可选静默激活增强，不依赖 `system_server` 注入或 Xposed/LSPosed。
3. **主屏软键盘三方案可选 + 防重开加固**：
   - 设置页「主屏键盘与输入适配」提供三种方案切换与实时交互动画预览，默认采用最稳零闪烁的 **方案 1：底部锚定抬升（`adjustPan`，`DISPLAY_IME_POLICY_FALLBACK_DISPLAY` + 矩阵底锚与触控逆映射）**，同时支持 **方案 2：虚拟屏高度缩放（`adjustResize`，防抖缩高 + 竖屏防横屏翻转 + 游戏自动降级）** 与 **方案 3：虚拟屏内原生键盘（`DISPLAY_IME_POLICY_LOCAL`）**；
   - 建屏时强制下发 `setShouldShowSystemDecors(displayId, false)`，杜绝 SystemUI 向虚拟屏注入幽灵状态栏与底部导航条；
   - 宿主 `MainActivity` 始终保持窗口可获焦（**严禁设置 `FLAG_NOT_FOCUSABLE`**，零返回键 ANR）；全策略虚拟屏均保留 `VIRTUAL_DISPLAY_FLAG_OWN_FOCUS`（防 Android 15 / ColorOS 15 下方案 1/2 因 `Display #0` 瞬时失焦触发 `PHASE_SERVER_ABORT_SHOW_IME_POST_LAYOUT` 导致无法弹键盘及全局 `AppSwitch` 焦点乒乓风暴）；按 `imePolicy` 分流触摸焦点同步：方案 1/2（`FALLBACK_DISPLAY`）在每次 `ACTION_DOWN` 与短按 `ACTION_UP` 注入前同步归还虚拟屏焦点，并在宿主 `onWindowFocusChanged(true)` 时失效旧缓存；方案 3（`LOCAL_IME`）附加 `FLAG_ALT_FOCUSABLE_IM` 并跳过打字期冗余 `setFocusedTask` 与 `dumpsys` 探测。
4. **主舞台统一采用 `TextureView` 满帧引擎**：
   - 针对 ColorOS 等国产 ROM 对前台挂载 `SurfaceView` / `CHANGE_FRAME_RATE_ALWAYS` 自动识别为视频层并锁 60Hz 的硬件策略，以及透明壁纸模式下切屏打洞闪屏问题，工作区统一使用 **`TextureView` 满帧模式**（全程 120Hz UI 高刷 + 主副切换零换绑、零打洞闪屏），已移除实验性 `SurfaceView` 分支与过渡截帧补丁。
5. **保留全场景自适应布局与动效**：横屏平板多窗（顶部副窗栏 + 主舞台 + 9:16 独立侧窗）与竖屏手机影院布局（顶部可收起 16:9 播放区 + 侧边副窗轨 + 主舞台）、0ms 主副互换及 Grace 弹性动效完整保留。
6. **无感降级与高风控兜底**：Shizuku 未授权时不阻塞主页使用（自动降级为原生全屏启动）；支付、银行、相机及防截屏网约车应用支持「原生屏直出名单」与窗口标题栏一键「弹射回原生屏」。

---

## 2. 已完成工作全量归档

### 阶段 A：基础架构、安全加固与代码质量治理

| 领域 | 已落地内容 | 关键文件 |
| --- | --- | --- |
| Shell 命令防注入加固 | 统一包名、Activity 组件名校验与 POSIX 单引号安全转义，封堵 `am start` / 分享命令拼接风险 | `hosting/.../ShellCommandSecurity.kt` |
| 侧滑捕获跨进程防伪造 | 引入一次性高熵 Token + 15 秒 TTL 的进程内 `PendingCaptureBridge`，替代明文导出 Intent Extra | `app/.../CornerQuickTriggerService.kt`<br>`app/.../MainActivity.kt` |
| 中转匣外部 URI 安全校验 | 拦截 `file://`、自身 FileProvider 回环 Authority 及 `..` 路径穿越，防止内部私有文件泄露 | `app/.../TransferShareReceiverActivity.kt`<br>`app/.../OneStepTransferShelf.kt` |
| 诊断与日志轮转体系 | 实现双文件大小上限轮转落盘（`HostLog`）、Shizuku 端环形诊断缓冲与一键/三击音量下键现场快照 `.zip` 导出 | `hosting/.../HostLog.kt`<br>`hosting/.../DiagnosticCollector.kt` |
| 无线 ADB 自动配对与密钥保护 | 修复配对码提取边界、mDNS 发现生命周期管理与本地 RSA 密钥读写权限保护 | `hosting/.../adb/*` |
| Compose 重组与内存治理 | 应用图标缓存支持 `onTrimMemory` 分级回收；波浪字母轨与拖拽偏移改为绘制/布局期读取，消除高频重组 | `app/.../WorkspaceModels.kt`<br>`app/.../GraceMotionEffects.kt`<br>`app/.../SlotTransitionEffects.kt` |

---

### 阶段 B：流畅度管线、高刷与省电保活

1. **触控注入全异步化与 `ACTION_MOVE` 防积压**
   - `IHostShell.aidl` 中 `injectTouchEvent`、`injectMultiTouchEvent`、`injectKeyEvent`、`injectKeyCombo`、`focusVirtualDisplay` 全面改为 `oneway` 异步 Binder 调用；
   - 新增 [TouchDispatchQueue.kt](../hosting/src/main/java/com/qingke/desk/hosting/TouchDispatchQueue.kt)：后台线程繁忙时自动合并/覆盖旧一帧 `ACTION_MOVE`，严格保序且绝不丢弃 `DOWN` / `UP` / `POINTER_DOWN` / `POINTER_UP` / `CANCEL`；
   - `HostShellService` 严格采用 `INJECT_INPUT_EVENT_MODE_ASYNC (0)` 配合 `TouchStreamSanitizer` 清洗多指序列。

2. **120Hz 系统满帧保持**
   - 默认渲染引擎设为 `TextureView`（`onestep_surface_view_engine_v2 = false`），移除消费者 `Surface` 上会触发 ColorOS 60Hz 视频层降频的 `Surface.setFrameRate(..., CHANGE_FRAME_RATE_ALWAYS)`；
   - `MainActivity.requestMaxRefreshRate()` 在 `onCreate`、`onResume`、`onWindowFocusChanged` 自动锁定同物理分辨率最高刷新率 DisplayMode。

3. **退后台断流省电与唤醒秒恢复**
   - `MainActivity` 进入 `onStop` 时调用 `vdController.suspendAllRenderingForBackground()` 解绑所有虚拟屏 `Surface`（`setSurface(null)`），**只断渲染流、不销毁 `VirtualDisplay` 与内部 Task**，杜绝后台发热耗电；
   - 回到前台 `onStart` / `onResume` 时调用 `resumeAllRenderingForForeground()` 立即重绑 `Surface` 并刷新末帧，零黑屏恢复。

4. **顶部/侧轨闲置副窗自动冻结 + 突破 8 小窗挂起限制**
   - 非活跃副窗无触摸满 10 秒后自动抓取轻量缩略图展示并解绑 `Surface` 释放 GPU/SurfaceFlinger 合成带宽，点击或拖拽时瞬时唤醒；副窗卡片右上角支持单窗「锁定保持实时刷新」（适合直播/视频挂机）；
   - 同时保活小窗上限默认设为 **`0`（不限制，超过 8 个小窗不再被挂起）**，设置页支持 `8 个 / 12 个 / 16 个 / 不限制` 四档切换，仅在系统回调 `TRIM_MEMORY_RUNNING_CRITICAL` 时启动极端低内存保护。

---

### 阶段 C：国产 ROM 兼容、返回退出与风控兜底（真机实测闭环）

1. **返回键路由、红果/抖音退出与 `NoFocusedWindow` ANR 根治**
   - **真机根因**：ColorOS 的全面屏边缘侧滑返回手势（`ColorSideGestureRight_displayId_0`）与三大金刚键均向 `displayId = 0` 发送 `KEYCODE_BACK`。若宿主窗口携带 `FLAG_NOT_FOCUSABLE`，`Display #0` 无焦点窗口，导致 `BackHandler` 无法触发且 5 秒后引发 `ANR: Application does not have a focused window`。
   - **最终方案**：移除宿主 `FLAG_NOT_FOCUSABLE`，保持 `Display #0` 始终可接收返回键并精准路由至最后交互的活跃小窗（`resolveBackTargetSlotId`）；补齐 `dumpsys` 对 ColorOS `ResumedActivity:` 与 `mFocusedApp` 的解析，支持 3.5 秒窗口内根页面连续返回自动退出回桌面。

2. **彻底消除退出回系统桌面后自动跳回 OneStep**
   - 移除了 `HostShellService.enforceTaskContainment` 与 `VdHostService.injectSlotBackOrDetectExit` 中仅凭“近期按过返回键 + `Display #0` 顶层非宿主”就盲目执行 `am start MainActivity` 的逻辑；
   - 现仅在日志确凿匹配到托管小窗应用的 `uid/pkg` 主动发起 `android.intent.category.HOME` 劫持时才将宿主拉回前台；用户主动上滑回系统桌面或双击返回退出时干脆利落绝不回跳。

3. **微信双重标题栏（及虚拟屏内多余系统底栏）根治**
   - 虚拟屏名称升级为全新命名空间 `"OneStep:vd"`（Shizuku UserService 升级至 `version(21)`），彻底隔离系统 `/data/system/display_settings.xml` 对历史虚拟屏名称持久化的 `shouldShowSystemDecors="true"` 污染；
   - 建屏时无条件执行 `ensureClearSystemDecors(displayId)` 并等待 `35ms` DisplayInfo 稳定后再启动目标应用。

4. **支付 / 银行 / 生物识别 / 网约车弹单全链路兜底**
   - **一键弹射回原生屏**：主窗与副窗标题栏均配备醒目琥珀色「原生」按钮，点击后优先通过 `moveRootTaskToDisplay(taskId, 0)` 将运行中任务无损移回物理主屏 `Display #0`（失败自动降级 `am start --display 0`），并释放原槽位；
   - **原生屏直出名单**：预置支付宝、云闪付、主流银行与各厂商系统相机包名（首次运行仅勾选本机已安装项），支持在设置中自由增删；
   - **网约车（滴滴等）弹单防黑屏**：受信任虚拟屏 Tier 0 优先尝试携带 `VIRTUAL_DISPLAY_FLAG_SECURE`（系统拒绝时自动无感降级 Tier 1），同时防逃逸守卫对已在物理主屏弹出高优全屏提示音/接单页的情况放行不强抢。

5. **侧边浮条首次滑动 100% 进主窗**
   - `CornerQuickTriggerService` 在前台服务生命周期内常驻持有并异步预热 `persistentShellPort`（不再每次滑动后 `close()` 销毁连接），超时放宽至 `3500ms`，彻底解决首次侧滑冷启动 Shizuku `app_process` 超时并被系统 BAL 拦截的问题。

---

### 阶段 D：UI 交互、系统栏适配与新版设置中心

1. **系统栏沉浸与纯透明小白条避让**
   - **小白条纯透明避让**：开启「底部手势小白条避让」后，工作区底部预留安全内边距防止遮挡应用底栏按钮，且避让区 **100% 纯透明**（无黑底色块）；
   - **三大金刚键自动沉浸收起**：经典三键导航下自动收起底部导航栏（边缘上滑临时呼出），彻底避免遮挡小窗底部功能键；
   - **顶部状态栏常驻开关**：支持在设置中一键切换沉浸全屏或保留系统时间/电量/信号状态栏。

2. **竖屏顶部 16:9 播放区收起与二次展开重构**
   - **消除隐形遮挡层**：收起隐藏后的 `AnimatedLiveSlotCard` 自动将几何 `offset` 移至屏幕外 `(-20000, -20000)`，既维持后台 `TextureView` 音频与画面不断流，又彻底根除透明 Compose 节点留在屏幕顶部吞掉点击的 Bug；
   - **三通道轻松展开**：
     1. 顶部收起条避开前置挖孔，底部居中放置宽大胶囊 `展开 [应用名] ▾`，采用单一 `awaitEachGesture` 同时响应**轻点即开**与**下滑 > 10dp 即开**；
     2. 主屏处于应用桌面时，右上角时钟工具栏提供青绿色 **`▾ 顶屏`** 胶囊；
     3. 主窗口运行应用时，24dp 窗口标题栏同样提供 **`▾ 顶屏`** 快捷按钮，单手在屏幕中部即可一键展开。

3. **分层卡片式工作区设置界面**
   - 重构 `OneStepWorkspaceOptionsSheet`：顶部展示 Shizuku 实时连接状态徽章与横向分类筛选胶囊（`全部 / 显示与系统栏 / 多窗保活 / 性能与兜底 / 侧滑手势 / 工具诊断`），下方采用语义化分组卡片与分段控制器（Segmented Control），所有开关即点即生效。

---

## 3. 核心改动文件索引

### `:hosting` 模块（系统宿主与输入/显示引擎）
- [IHostShell.aidl](../hosting/src/main/aidl/com/qingke/desk/hosting/IHostShell.aidl) / [IHostShellEventCallback.aidl](../hosting/src/main/aidl/com/qingke/desk/hosting/IHostShellEventCallback.aidl)：`oneway` 高频输入注入接口、虚拟屏管理与事件回调契约。
- [HostShellService.kt](../hosting/src/main/java/com/qingke/desk/hosting/HostShellService.kt)：Shizuku `UserService` 核心实现（分级 Flags 建屏、`ensureClearSystemDecors`、`DISPLAY_IME_POLICY_LOCAL`、异步触控/按键注入、`ACTION_UP` 后焦点同步、精准 Home 劫持拦截、原生屏任务弹射）。
- [TouchDispatchQueue.kt](../hosting/src/main/java/com/qingke/desk/hosting/TouchDispatchQueue.kt) / [TouchStreamSanitizer.kt](../hosting/src/main/java/com/qingke/desk/hosting/TouchStreamSanitizer.kt)：非阻塞单线程触控分发队列（`ACTION_MOVE` 最新帧合并）与多指事件状态机清洗。
- [ShellPort.kt](../hosting/src/main/java/com/qingke/desk/hosting/ShellPort.kt)：Shizuku 服务绑定桥接（当前 `UserServiceArgs.version(32)`）。
- [VdHostService.kt](../hosting/src/main/java/com/qingke/desk/hosting/VdHostService.kt) / [VdHostController.kt](../hosting/src/main/java/com/qingke/desk/hosting/VdHostController.kt)：多槽位生命周期、前后台断流/恢复、可配置保活上限、ColorOS 栈顶解析与连续返回退出检测。
- [OneStepSlotView.kt](../hosting/src/main/java/com/qingke/desk/hosting/ui/OneStepSlotView.kt)：`TextureView` 渲染承载、同步截帧与底边取色器 `OneStepSlotSnapshotRegistry` 与统一多指触控映射器。
- [ShellCommandSecurity.kt](../hosting/src/main/java/com/qingke/desk/hosting/ShellCommandSecurity.kt)：包名/组件名安全校验与 Shell 参数单引号转义。

### `:app` 模块（多窗工作区、手势与交互）
- [MainActivity.kt](../app/src/main/java/com/qingke/desk/onestep/MainActivity.kt)：沉浸式系统栏控制、手势/三键导航识别、120Hz 高刷请求、常驻窗口焦点保障与前后台生命周期联动。
- [CornerQuickTriggerService.kt](../app/src/main/java/com/qingke/desk/onestep/CornerQuickTriggerService.kt)：边缘悬浮呼出条、常驻 `persistentShellPort` 预热绑定与前台应用安全捕获。
- [ShellSettings.kt](../app/src/main/java/com/qingke/desk/core/data/ShellSettings.kt)：全部工作区偏好持久化与默认原生直出高风控包名库。
- [AppCenterPage.kt](../app/src/main/java/com/qingke/desk/shell/AppCenterPage.kt)：多窗状态编排、精准返回路由、闲置副窗自动冻结调度、横屏播放自动升顶/降回、底部 `#1E1E1E` 亮白小白条融合底板与 1500ms 后台断流防抖。
- [WorkspacePanes.kt](../app/src/main/java/com/qingke/desk/shell/WorkspacePanes.kt)：主舞台 Niagara 桌面、9:16 侧窗及顶部 16:9 播放区（含无冲突收起/展开手势与快捷按钮）。
- [SlotTransitionEffects.kt](../app/src/main/java/com/qingke/desk/shell/SlotTransitionEffects.kt)：持久挂载图层 `UnifiedLiveSlotsLayer`、收起态屏幕外保活偏移与主/副窗标题栏操作区。
- [WorkspaceOverlays.kt](../app/src/main/java/com/qingke/desk/shell/WorkspaceOverlays.kt)：新版分类卡片式工作区设置面板与应用多选弹窗（含隐私隐藏与固定收藏管理）。
- [Mode2TilingWorkspace.kt](../app/src/main/java/com/qingke/desk/shell/Mode2TilingWorkspace.kt) / [Mode2TilingState.kt](../app/src/main/java/com/qingke/desk/shell/Mode2TilingState.kt) / [BspSplitTree.kt](../app/src/main/java/com/qingke/desk/shell/BspSplitTree.kt)：模式二渐进式平铺多窗工作区、BSP 分割引擎、毛玻璃无缝拖拽遮罩与组合预设。
- [ModeControlHubScreen.kt](../app/src/main/java/com/qingke/desk/onestep/ModeControlHubScreen.kt) / [EdgeSwipeAppDrawerOverlay.kt](../app/src/main/java/com/qingke/desk/onestep/EdgeSwipeAppDrawerOverlay.kt)：双模式控制中心与全局边缘侧滑 A–Z 波浪抽屉。
- [TopCastDlnaServer.kt](../app/src/main/java/com/qingke/desk/cast/TopCastDlnaServer.kt) / [TopCastController.kt](../app/src/main/java/com/qingke/desk/cast/TopCastController.kt)：模式一顶屏 DLNA / UPnP 投屏接收端与 Media3 硬解播放器。

---

## 4. 常用构建、测试与真机调试命令

在项目根目录（Windows PowerShell）执行：

```powershell
# 1. 编译 Debug APK 并运行全模块（:hosting + :app）单元测试
.\gradlew.bat :app:assembleDebug :hosting:testDebugUnitTest :app:testDebugUnitTest --no-daemon

# 2. 编译并直接安装到已连接真机
.\gradlew.bat :app:installDebug --no-daemon

# 3. 查看在线真机虚拟屏任务栈状态
C:\jjkkk\Android\platform-tools\adb.exe shell "dumpsys activity activities | grep -E 'Display #|Task\{|topResumedActivity|mResumedActivity|ResumedActivity:|mFocusedApp'"
```

---

## 5. 注意事项与后续可选演进方向

1. **升级 Shizuku 宿主代码必升版本号**：每次修改 `hosting` 模块下运行在 Shizuku 进程内的 `HostShellService.kt` 或 `IHostShell.aidl` 时，务必同步递增 `ShellPort.kt` 中的 `UserServiceArgs.version(...)`（当前为 `32`），确保 Shizuku 守护进程热替换旧实例。
2. **微信历史视图缓存提示**：若设备曾运行过极早期开启了 `SystemDecors` 的旧版进程，首次覆盖安装后划掉后台旧微信进程重开一次即可彻底稳定在单标题栏状态。
3. **后续可选增强方向**（按需开启，当前未做超范围改动）：
   - 支持按单应用记忆「偏好横屏 / 偏好竖屏 / 锁定实时刷新」独立配置；
   - 为侧边呼出浮条增加自定义透明度、长度与震动强度调节；
   - 针对折叠屏展开/折叠态切换增加独立比例记忆。
