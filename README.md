# One Step

**免 Root、基于 Shizuku 的 Android 多路并发虚拟屏多任务工作区（支持横屏平板 + 竖屏手机自适应）**

本项目独立提取自车载/桌面终端的第三屏「一步多窗（One Step）」工作区与 `:hosting` 虚拟屏宿主引擎，采用纯 Kotlin + Jetpack Compose + Shizuku UID 2000 `UserService` 架构，无需 Root、无需 Xposed，即可在单台 Android 平板或手机上实现真正的多应用同屏并发运行、0ms 无缝主副互换、原生 10 指多点触控与虚拟屏防遮挡快捷输入。

---

## 核心特性

### 1. 双端自适应布局（横屏平板 & 竖屏手机）
- **横屏平板模式**：
  - **顶部工具栏**：快捷工具抽屉、快速切应用、手电筒、Shizuku 截屏、24 条内存剪贴板历史、工作区设置、主副左右翻转、外发自由小窗。
  - **顶部实时副任务栏**：默认 4 格（支持开启「无限小窗」横向无限收纳），空格点「＋」收纳当前主应用，已有缩略窗**点按 0ms 主副互换**（不重启应用）、**向上滑出退回后台**。
  - **主区域（~73%）+ 独立 9:16 竖屏侧窗（~27%）**：主区支持 CarPlay 极简圆角应用启动台或真实横屏大窗，侧窗专为微信/抖音/小红书等竖屏 App 定制，支持窗内直接滑动交互。
- **竖屏手机模式**：
  - 自动识别竖屏容器比例并避让顶部挖孔/状态栏；
  - 顶部 4 格/无限实时竖屏小窗缩略栏 + 全宽原生竖屏主舞台（动态匹配手机宽高比，零黑边）；
  - 支持一键展开**上下双窗分屏**与上下翻转，旋转屏幕时已运行的所有虚拟屏槽位自动热切换逻辑朝向且**不重启应用**。

### 2. 免 Root 受信任虚拟屏多窗引擎（`:hosting`）
- **Shizuku UID 2000 `HostShellService`**：以 `com.android.shell` 身份创建携带 `VIRTUAL_DISPLAY_FLAG_TRUSTED | OWN_FOCUS | OWN_CONTENT_ONLY | SUPPORTS_TOUCH` 的受信任独立焦点虚拟屏（严禁携带 `PRESENTATION` 与 `PUBLIC`，避免触发抖音直播自动投屏及跨槽位探测）。
- **高刷虚拟屏**：Android 15+ 自动通过 `VirtualDisplayConfig.Builder.setRequestedRefreshRate(...)` 匹配物理屏刷新率（120Hz / 144Hz）。
- **毫秒级任务栈防逃逸守卫**：通过 `IActivityTaskManager.registerTaskStackListener` 实时监听任务栈变化，防止微信朋友圈、B站视频详情、抖音设置页等二级页面或 `singleTask` Activity 逃逸回主物理屏（display 0）。
- **僵尸虚拟屏生存守卫**：通过 `IBinder.linkToDeath` 绑定宿主进程生存令牌，主进程崩溃、强杀或覆盖安装时自动释放全部虚拟屏。
- **零阻塞原生 10 指多点触控**：通过 `oneway` Binder 直连 `InputManagerGlobal.injectInputEvent(ASYNC)` + `MotionEvent.setDisplayId(displayId)`，支持双指缩放地图/图片与多指触控，彻底告别 `/system/bin/input` 子进程高延迟。
- **虚拟屏打字防遮挡双层优化**：
  - 创建虚拟屏时通过 `IWindowManager.setDisplayImePolicy(displayId, FALLBACK_DISPLAY)` 将软键盘引导至主屏全宽弹出；
  - 主区与副窗均内置「⌨ 输入」按钮，点击呼出主屏大键盘快捷输入条，支持中文/Emoji 一键填入或直接发送（剪贴板 + `KEYCODE_PASTE` / `KEYCODE_ENTER`）。

---

## 模块结构

```text
one-step/
├── app/                                      # 独立参考工程入口（横屏平板 + 竖屏手机自适应）
│   └── src/main/java/com/qingke/desk/
│       ├── onestep/MainActivity.kt           # 沉浸式全屏入口（支持 fullUser 动态旋转不断流）
│       ├── shell/AppCenterPage.kt            # One Step 一步多任务工作区 UI（横/竖双布局 + 快捷输入条 + 剪贴板）
│       ├── core/data/ShellSettings.kt        # 轻量本地配置持久化（固定应用、无限小窗、上次副窗恢复）
│       └── core/ui/DeskUiShim.kt             # 半透明磨砂玻璃容器与动效工具
└── hosting/                                  # 独立可复用的 Shizuku 虚拟屏多窗引擎模块
    └── src/main/
        ├── aidl/.../IHostShell.aidl          # 宿主进程 ↔ Shizuku UID 2000 用户服务通信契约
        └── java/com/qingke/desk/hosting/
            ├── HostShellService.kt           # UID 2000 虚拟屏创建、防逃逸守卫、多指触控注入、IME 策略
            ├── ShellPort.kt                  # Shizuku UserService 生命周期与 Binder 通道封装
            ├── VdHostService.kt              # 前台多槽位并发虚拟屏池（自动休眠/唤醒与窗口策略配置）
            ├── VdHostController.kt           # Compose 侧状态流与槽位调度控制器
            ├── MiStepSlotModels.kt           # 槽位宽高比与动态视窗逻辑分辨率模型
            ├── ShizukuGate.kt                # Shizuku 安装/运行/授权状态检测与监听
            └── ui/
                ├── MiStepSlotView.kt         # TextureView 零黑边硬件渲染 + 10 指多点触控透传组件
                └── ShizukuGuide.kt           # Shizuku 一键授权引导页
```

---

## 环境要求与构建

- **Android 版本**：Android 8.0+（API 26+），推荐 Android 13 ~ 17（支持完整 `TRUSTED + OWN_FOCUS` 虚拟屏与高刷）
- **权限前置**：设备需安装并启动 [Shizuku](https://shizuku.rikka.app/)（无线调试启动即可，**无需 Root**）
- **构建环境**：JDK 17、Android SDK 37

```bash
# 编译 Debug APK
./gradlew :app:assembleDebug

# 输出路径
# app/build/outputs/apk/debug/app-debug.apk
```

---

## 使用说明

1. 安装并启动 **Shizuku**（可通过系统「开发者选项 → 无线调试」免电脑启动）；
2. 打开 **One Step**，点击顶部「授权 Shizuku」授予一次性权限；
3. **横屏平板**：在主区点击任意应用启动，点顶部「＋」收纳到副任务栏，点按副窗格 0ms 互换主副，向上滑出关闭副窗；右侧独立 9:16 竖屏副窗可直接点选微信/抖音等并排交互；
4. **竖屏手机**：顶部 4 格实时小窗 + 下方全宽原生竖屏主窗，点击主区右上角「双窗」或顶栏翻转按钮即可随时展开上下双窗分屏；
5. 在窄小窗内打字时，先轻点应用内输入框，再点窗口标题栏「⌨ 输入」按钮即可用主屏全宽键盘舒适输入中文并一键填入/发送。

---

## 致谢与参考

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)
- [LSPosed/AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)
- 交互与底层机制设计参考了 [JIUSIS/MiStep](https://github.com/JIUSIS/MiStep)、[sunshine0523/Mi-Freeform](https://github.com/sunshine0523/Mi-Freeform) 与 [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) 的优秀实践。
