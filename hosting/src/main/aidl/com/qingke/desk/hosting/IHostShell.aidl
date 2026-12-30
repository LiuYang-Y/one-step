// 本应用进程  <->  Shizuku 用户服务进程 之间的唯一接口。
//
// 用户服务由 Shizuku 以 app_process 起在 **uid 2000（shell）** 下，
// 因此这里既可以执行 shell 命令（am / input / wm），也可以直接以 shell 权限
// 创建带 VIRTUAL_DISPLAY_FLAG_TRUSTED + VIRTUAL_DISPLAY_FLAG_OWN_FOCUS 的受信任虚拟屏，
// 并监听任务栈防止小窗内应用的二级页面（朋友圈/视频详情/设置页等）逃逸回主物理屏。
package com.qingke.desk.hosting;

import android.os.ParcelFileDescriptor;
import android.view.Surface;
import com.qingke.desk.hosting.IHostShellEventCallback;

interface IHostShell {

    /**
     * 执行一条 shell 命令行。
     *
     * @return [exitCode, stdout, stderr]；exitCode 以字符串形式返回。
     */
    String[] exec(String command);

    /**
     * 以 shell（UID 2000）权限创建受信任、独立焦点的虚拟屏。
     *
     * @return 新建虚拟屏的 displayId（> 0），失败返回 -1。
     */
    int createVirtualDisplay(String name, int width, int height, int densityDpi, in Surface surface);

    /** 动态调整由本服务创建的虚拟屏逻辑分辨率与密度。 */
    boolean resizeVirtualDisplay(int displayId, int width, int height, int densityDpi);

    /** 热切换由本服务创建的虚拟屏输出 Surface（传 null 可暂挂输出）。 */
    boolean setVirtualDisplaySurface(int displayId, in Surface surface);

    /** 释放由本服务创建的虚拟屏。 */
    void releaseVirtualDisplay(int displayId);

    /**
     * 注册/注销「托管包名 -> 目标虚拟屏 displayId」防逃逸映射。
     * displayId <= 0 表示注销该包名的防逃逸拦截（如关闭槽位或用户主动外发全屏时）。
     */
    void setHostedPackageDisplay(String packageName, int displayId);

    /** 告知宿主桌面应用包名（用于精准区分“子页面逃逸”与“用户主动回桌面开应用”）。 */
    void setHostAppPackage(String packageName);

    /**
     * 绑定宿主客户端生存令牌（linkToDeath）：
     * 一旦宿主进程崩溃、被强杀或覆盖安装，服务端立刻释放全部虚拟屏并退出，杜绝僵尸虚拟屏残留。
     */
    void bindClientToken(IBinder clientToken);

    /**
     * 异步（oneway）向指定虚拟屏实时注入触摸事件（DOWN / MOVE / UP / CANCEL），
     * 绕过 /system/bin/input 子进程 fork，实现原生级跟手滑动与长按拖拽。
     */
    oneway void injectTouchEvent(int displayId, int action, float x, float y, long downTimeMs, long eventTimeMs);

    /**
     * 异步（oneway）向指定虚拟屏注入多指触控事件（参考 scrcpy 多指针数组），
     * 支持高德地图/图片浏览等应用的双指捏合缩放与多点触控。
     * action 保留原始 MotionEvent.action（包含 ACTION_POINTER_DOWN / UP 指针索引位）。
     */
    oneway void injectMultiTouchEvent(
        int displayId,
        int action,
        int pointerCount,
        in int[] pointerIds,
        in float[] xs,
        in float[] ys,
        long downTimeMs,
        long eventTimeMs
    );

    /**
     * 设置指定虚拟屏的输入法弹出策略（参考 Mi-Freeform / AOSP IWindowManager.setDisplayImePolicy）：
     * 0 = LOCAL（虚拟屏内弹出），1 = FALLBACK_DISPLAY（主屏全宽弹出，避免遮挡窄竖屏小窗），2 = HIDE。
     */
    boolean setDisplayImePolicy(int displayId, int imePolicy);

    /** 异步（oneway）向指定虚拟屏注入按键事件（如返回键 / 粘贴键 / 回车键）。 */
    oneway void injectKeyEvent(int displayId, int keyCode);

    /** 异步（oneway）向指定虚拟屏注入带修饰键的组合按键（如 Ctrl+A 全选）。 */
    oneway void injectKeyCombo(int displayId, int keyCode, int metaState);

    /**
     * 以 shell（UID 2000）权限通过 AudioPolicy Loopback / REMOTE_SUBMIX 捕获系统内录音频（48kHz 16-bit 立体声 PCM），
     * 并将原始 PCM 流实时写入传入管道，供局域网无线投屏同步传声（零弹窗、免 Root）。
     *
     * targetUid > 0 时启用按应用 UID 音频分离（仅捕获该副屏应用的声音，主屏 QQ 音乐等其它应用继续走本机扬声器，
     * 同时临时对 targetPackage 开启 TAKE_AUDIO_FOCUS 忽略以实现双音区并发播放，停止时自动恢复）；
     * targetUid <= 0 时捕获全局系统音频。
     *
     * 返回 "OK:AudioPolicy" / "OK:REMOTE_SUBMIX" 或 "ERR:<详细原因>" 便于诊断。
     */
    String startAudioCapture(
        in ParcelFileDescriptor writePipe,
        int sampleRate,
        int channelCount,
        int targetUid,
        String targetPackage
    );

    /** 停止系统内录音频采集并释放 AudioRecord（立刻恢复本机扬声器输出）。 */
    void stopAudioCapture();

    // 下面两个是 Shizuku 用户服务的约定方法：服务端在解绑/退出时会回调。
    void destroy();

    void exit();

    /** 同步主进程的诊断日志开关，开启后记录触摸注入与清洗细节到环形缓冲。 */
    void setDiagnosticLoggingEnabled(boolean enabled);

    /** 拉取 HostShellService 环形诊断日志（受 Binder 体积保护截断）。 */
    String dumpDiagnosticLog();

    /** 执行有界输出上限的 shell 命令（防止 dumpsys / logcat 触发 Binder 1MB 上限）。 */
    String[] execBounded(String command, int maxOutputBytes);

    /**
     * 检查目标虚拟屏是否已有活跃任务；若虚拟屏已空且宿主位于 Display #0 前台，
     * 则将 Display #0 上匹配 packageName 与 userId 的任务无感迁回目标虚拟屏。
     * 返回：-1 = 宿主不在前台，0 = 未找到任务，1 = 已在目标虚拟屏中，2 = 已从主屏迁回。
     */
    int reclaimPackageToDisplay(String packageName, int userId, int targetDisplayId);

    /** 安全解绑并重绑指定虚拟屏当前 Surface（setSurface(null) -> setSurface(cur)），修复锁屏/后台返回后渲染管线失步。 */
    boolean refreshVirtualDisplaySurface(int displayId);

    /** 注册宿主事件回调（虚拟屏根页面返回退出等实时推送）。 */
    void setEventCallback(IHostShellEventCallback callback);

    /** 主动将系统焦点切至指定虚拟屏，确保侧滑返回与键盘输入精准命中当前活跃主窗。 */
    oneway void focusVirtualDisplay(int displayId);

    /** 宿主 Activity 失去前台（onPause）时触发一次系统日志校验，防止虚拟屏应用（如抖音/红果）劫持桌面。 */
    oneway void checkHostedHomeHijack();

    /**
     * 将指定虚拟屏中的运行任务无缝弹射回物理主屏 Display #0（用于支付、银行、生物识别或 FLAG_SECURE 兜底）。
     * 内部先注销防逃逸拦截，再调用 moveRootTaskToDisplay(taskId, 0) 并置前聚焦。
     */
    boolean ejectDisplayTasksToDefault(int sourceDisplayId, String packageName, int userId);

    /**
     * 按目标输入法策略创建受信任虚拟屏：
     * - imePolicy == 0 (LOCAL)：携带 VIRTUAL_DISPLAY_FLAG_OWN_FOCUS 防止屏内键盘连打重开；
     * - imePolicy != 0 (FALLBACK_DISPLAY)：省略 VIRTUAL_DISPLAY_FLAG_OWN_FOCUS，避免 AOSP Android 14/15
     *   在收起键盘或返回设置页后复点已聚焦输入框时无法触发 WINDOW_GAINED_FOCUS 导致 IMMS 拒绝弹键盘。
     */
    int createVirtualDisplayWithPolicy(
        String name,
        int width,
        int height,
        int densityDpi,
        in Surface surface,
        int imePolicy
    );

    /** 将源虚拟屏上的全部运行中任务无损迁移至目标虚拟屏（用于跨 LOCAL/FALLBACK 热切键盘模式不断线）。 */
    boolean migrateDisplayTasks(int fromDisplayId, int toDisplayId);

    /** 同步宿主 Display #0 物理屏软键盘当前是否可见，用于 FALLBACK_DISPLAY 触摸焦点精确分流。 */
    oneway void setHostImeVisible(boolean visible);

    /**
     * 毫秒级读取主物理屏（Display #0）当前最顶层活跃任务信息：
     * 返回 [packageName, topActivityName, userId, taskId, isHome]；探测失败返回 null。
     * 用于模式二侧滑悬浮抽屉实时识别原生前台应用（兼容双开 userId，无需 fork dumpsys）。
     */
    String[] getTopDefaultDisplayTask();

    /**
     * 仅在检测到主物理屏（Display #0）软键盘处于可见态时安全收起键盘，
     * 避免原生应用一步切入多窗分屏时软键盘残留在转场中间（未弹出时绝不误触返回）。
     */
    boolean hideDefaultDisplayIme();

    /**
     * 配置实验性「系统桌面点击图标白名单接管」包名集合（空数组表示关闭）。
     * 基于现有 ITaskStackListener 零轮询事件驱动，仅在从桌面切入白名单应用时回调宿主。
     */
    void setDesktopInterceptPackages(in String[] packages);
}
