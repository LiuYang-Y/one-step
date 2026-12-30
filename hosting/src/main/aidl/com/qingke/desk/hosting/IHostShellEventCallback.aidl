// HostShellService -> 主应用进程的异步事件回调通道（oneway，防止跨进程死锁）。
package com.qingke.desk.hosting;

oneway interface IHostShellEventCallback {
    /**
     * 当某个托管虚拟屏中的前台应用在根页面通过返回手势退出（moveTaskToBack / onBackPressedOnTaskRoot /
     * 任务移除导致虚拟屏空栈）时回调主进程，使 One Step 自动切回软件列表页。
     */
    void onDisplayRootExited(int displayId, String reason);

    /**
     * 实验性桌面白名单接管：当用户从系统桌面点击白名单中的应用图标并启动到 Display #0 前台时触发。
     */
    void onDesktopWhitelistAppLaunched(String packageName, String activityName, int userId, int taskId);
}
