# One Step

**免 Root、基于 Shizuku 的 Android 多路并发虚拟屏多任务工作区（支持横屏平板 + 竖屏手机自适应）**

本项目独立提取并重构自车载/桌面终端的「一步多窗（One Step）」工作区与 `:hosting` 虚拟屏宿主引擎，采用纯 Kotlin + Jetpack Compose + Shizuku UID 2000 `UserService` 架构，无需 Root、无需 Xposed，即可在单台 Android 平板或手机上实现真实壁纸极简桌面、Grace 风格物理动效、硬件无上限高刷、多应用同屏并发运行、0ms 无缝主副互换与原生 10 指多点触控。

---

## 核心特性

### 1. 双端自适应零黑边工作区（横屏平板 & 竖屏手机）
- **横屏平板模式**：
  - **顶部实时副任务栏**：默认 4 格（支持开启「无限小窗」横向无限收纳），与主舞台严格等比（零黑边、无裁剪）；空格点「＋」收纳当前主应用，已有缩略窗**点按 0ms 主副互换**（不重启应用）、**向上滑出退回后台**。
  - **主区域 + 独立 9:16 竖屏侧窗**：主区支持真实壁纸极简启动台或大窗应用，窗口顶部采用 24dp 独立标题栏（不遮挡应用右上角按钮）；右侧独立 9:16 竖屏侧窗专为微信/抖音/小红书等竖屏 App 定制，支持窗内直接滑动交互。
- **竖屏手机模式**：
  - 自动识别竖屏容器比例并避让顶部挖孔/状态栏；
  - 顶部 4 格/无限实时竖屏小窗缩略栏 + 全宽原生竖屏主舞台；
  - 支持一键展开**上下双窗分屏**与上下翻转，旋转屏幕时已运行的所有虚拟屏槽位自动热切换逻辑朝向且**不重启应用**。

### 2. 真实壁纸极简桌面 & Grace 风格物理动效
- **真实系统壁纸透出**：采用 `Theme.OneStep.Wallpaper` 直接呈现系统真实壁纸，搭配柔和壁纸文字阴影与自适应动态微暗蒙层。
- **中文拼音检索**：基于 `Transliterator("Han-Latin")` 构建全拼与首字母索引（如输入 `wx` 秒搜微信）。
- **主屏 ↔ 全部应用双向升降联动**：支持手势/状态中断后从当前姿态平滑接续。
- **弹性橡皮筋悬浮球（右下角）**：
  - **轻点**：悬浮球沿三次贝塞尔弧线起飞，按切线角度微倾并随速度拉伸，丝滑形变为顶部药丸搜索栏；
  - **上滑**：通过柔边径向水波纹遮罩揭示全部应用抽屉；
  - **长按**：直接打开工作区设置。
- **零重组物理高斯波浪字母滑轨**：右侧 A–Z 滑轨在 `graphicsLayer` 绘制层实时计算高斯波浪偏移与跟随手指的大字母气泡，配合 `TextHandleMove` 触感反馈，拖拽零重组卡顿。

### 3. 免 Root 受信任虚拟屏引擎（`:hosting`）
- **Shizuku UID 2000 `HostShellService`**：以 `com.android.shell` 身份创建携带 `VIRTUAL_DISPLAY_FLAG_TRUSTED | OWN_FOCUS | OWN_CONTENT_ONLY | SUPPORTS_TOUCH` 的受信任独立焦点虚拟屏。
- **帧率无上限**：主窗口、虚拟屏与 `Surface.setFrameRate` 均移除人为上限，直通物理屏幕硬件最高刷新率（120Hz / 144Hz / 165Hz+），并适配 Android 15+ 触控升频与 `requestedFrameRate`。
- **毫秒级任务栈防逃逸 & 返回键防劫持**：
  - 通过 `IActivityTaskManager.registerTaskStackListener` 实时拉回逃逸到 Display #0 的子页面；
  - 严格校验 `KeyEvent.setDisplayId` 后再注入虚拟屏返回事件，并双层拦截抖音等应用在根页面发送 `CATEGORY_HOME` 劫持系统桌面的行为，确保退出应用后稳稳停留在 One Step 主屏。
- **僵尸虚拟屏生存守卫**：通过 `IBinder.linkToDeath` 绑定宿主进程生存令牌，主进程崩溃、强杀或覆盖安装时自动释放全部虚拟屏。
- **零阻塞原生 10 指多点触控**：`oneway` Binder 直连 `InputManagerGlobal.injectInputEvent(ASYNC)` + `MotionEvent.setDisplayId(displayId)`。
- **软键盘主屏回退 & 无线调试自动配置**：通过 `IWindowManager.setDisplayImePolicy(displayId, FALLBACK_DISPLAY)` 引导输入法在主屏全宽弹出；内置无线调试配对码自动识别与内嵌 Shell 桥接。

---

## 模块结构

```text
one-step/
├── app/                                      # 独立参考工程入口（横屏平板 + 竖屏手机自适应）
│   ├── proguard-rules.pro                    # Release R8 混淆与资源压缩规则
│   └── src/main/java/com/qingke/desk/
│       ├── onestep/MainActivity.kt           # 沉浸式全屏入口（高刷解锁 + 真实壁纸 + fullUser 不断流）
│       ├── shell/
│       │   ├── AppCenterPage.kt              # 一步多任务工作区状态编排与系统返回接管
│       │   ├── GraceMotionEffects.kt         # Grace 动效模块（升降联动、橡皮筋悬浮球、贝塞尔/水波纹、波浪滑轨）
│       │   ├── WorkspacePanes.kt             # 主舞台、顶部缩略栏与竖屏侧窗 UI
│       │   ├── WorkspaceModels.kt            # 应用模型与中文拼音索引（Han-Latin）
│       │   └── WorkspaceOverlays.kt          # 工作区设置与常驻应用选择弹窗
│       ├── core/data/ShellSettings.kt        # 轻量本地配置持久化
│       └── core/ui/DeskUiShim.kt             # 半透明磨砂玻璃容器与动效工具
└── hosting/                                  # 独立可复用的 Shizuku 虚拟屏多窗引擎模块
    └── src/main/
        ├── aidl/.../IHostShell.aidl          # 宿主进程 ↔ Shizuku UID 2000 用户服务通信契约
        └── java/com/qingke/desk/hosting/
            ├── HostShellService.kt           # UID 2000 虚拟屏创建、防逃逸/防 HOME 劫持、多指触控注入
            ├── EmbeddedShellBridge.kt        # 内嵌 Shell 桥接与本地 ADB 联动
            ├── ShellPort.kt                  # Shizuku UserService 生命周期与 Binder 通道封装
            ├── VdHostService.kt              # 前台多槽位并发虚拟屏池（自动休眠/唤醒与退出检测）
            ├── VdHostController.kt           # Compose 侧状态流与槽位调度控制器
            ├── OneStepSlotModels.kt           # 槽位宽高比与动态视窗逻辑分辨率模型
            ├── ShizukuGate.kt                # Shizuku 安装/运行/授权状态检测与监听
            ├── adb/                          # 无线调试自动发现、配对与本地 ADB 连接管理
            └── ui/
                ├── OneStepSlotView.kt         # TextureView 零黑边硬件渲染 + 10 指多点触控透传组件
                └── ShizukuGuide.kt           # Shizuku 一键授权与无线调试引导页
```

---

## 环境要求与构建

- **Android 版本**：Android 8.0+（API 26+），推荐 Android 13 ~ 17（支持完整 `TRUSTED + OWN_FOCUS` 虚拟屏与高刷）
- **权限前置**：设备需安装并启动 [Shizuku](https://shizuku.rikka.app/)（无线调试启动即可，**无需 Root**）
- **构建环境**：JDK 17、Android SDK 37

```bash
# 编译 Debug APK
./gradlew :app:assembleDebug

# 编译 Release R8 压缩 APK
./gradlew :app:assembleRelease
```

---

## 使用说明

1. 安装并启动 **Shizuku**（可通过系统「开发者选项 → 无线调试」免电脑启动）；
2. 打开 **One Step**，点击「⚡ 授权 Shizuku」授予一次性权限；
3. **极简桌面操作**：
   - 轻点右下角**蓝色悬浮球**（或顶部搜索图标）搜索应用（支持中文拼音首字母）；
   - **上滑悬浮球**以水波纹动画展开全部应用，**长按悬浮球**进入工作区设置；
   - 拖动右侧**波浪字母滑轨**快速筛选并直达对应首字母应用；
4. **多窗并发**：
   - 在主区点击任意应用启动，点顶部「＋」收纳到副任务栏，点按副窗格 0ms 互换主副，向上滑出关闭副窗；
   - 横屏右侧独立 9:16 竖屏副窗（或手机端上下双窗分屏）可同时运行另一款应用。

---

## 致谢与参考

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)
- [LSPosed/AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)
- 底层虚拟屏与交互设计参考了 [JIUSIS/MiStep](https://github.com/JIUSIS/MiStep)、[sunshine0523/Mi-Freeform](https://github.com/sunshine0523/Mi-Freeform)、[Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)、[Niagara Launcher](https://github.com/NiagaraLauncher/Niagara-Issues) 与 [Galaxy-rio/GraceLauncher](https://github.com/Galaxy-rio/GraceLauncher) 的优秀实践。
