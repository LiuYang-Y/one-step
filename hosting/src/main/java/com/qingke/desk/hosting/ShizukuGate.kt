package com.qingke.desk.hosting

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.io.File
import rikka.shizuku.Shizuku

/**
 * Shizuku 的四种状态。**这四种在界面上是四套不同的提示**，不能合并成"不可用"一句话：
 * 用户能做的事完全不同（装 App / 去启动 / 点授权 / 直接用）。
 */
enum class ShizukuStatus {
    /** 设备上根本没装 Shizuku。 */
    NOT_INSTALLED,

    /** 装了，但服务没跑起来 —— 非 root 设备**每次重启手机后都会回到这个状态**。 */
    NOT_RUNNING,

    /** 服务在跑，但本应用没被授权。需要用户在弹窗里点"允许"。 */
    NOT_AUTHORIZED,

    /** 可用。 */
    READY,
}

/**
 * Shizuku 状态与授权的唯一切入口。
 *
 * 设计上刻意**不替用户做任何决定**：
 *   · 不自动调 requestPermission（弹窗必须由用户自己看、自己点）；
 *   · 不自动跳 Shizuku App（只在提示页里给按钮和步骤说明）；
 *   · 每次读取都是现查，不缓存结论 —— 用户随时可能在别处把服务启起来。
 */
object ShizukuGate {

    const val SHIZUKU_PACKAGE: String = "moe.shizuku.privileged.api"

    /** 任意自定义值即可，只用于区分多个请求。 */
    const val PERMISSION_REQUEST_CODE: Int = 8801

    fun isInstalled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                SHIZUKU_PACKAGE,
                PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        }
        true
    }.getOrDefault(false)

    fun status(context: Context): ShizukuStatus {
        // debug 验收用的假状态优先。发布构建里它恒为 null（见 ShizukuDebugOverride）。
        ShizukuDebugOverride.read(context)?.let { return it }

        if (EmbeddedShellBridge.isAlive()) return ShizukuStatus.READY

        // pingBinder() 优先于 isInstalled()：兼容 Sui、改包名或受限包可见性设备。
        val alive = runCatching { Shizuku.pingBinder() }.onFailure {
            HostLog.w("pingBinder threw ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
        if (!alive) {
            return if (isInstalled(context)) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        }

        // 注意：未授权时 checkSelfPermission() 会抛 SecurityException 而不是返回 DENIED，
        // 所以要包 runCatching，不能只比返回值。
        val granted = runCatching { Shizuku.checkSelfPermission() }
            .getOrDefault(PackageManager.PERMISSION_DENIED)
        return if (granted == PackageManager.PERMISSION_GRANTED) {
            ShizukuStatus.READY
        } else {
            ShizukuStatus.NOT_AUTHORIZED
        }
    }

    fun isPermissionPermanentlyDenied(): Boolean =
        runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    /**
     * 订阅 Shizuku Binder 连接/断开事件，返回一个 [AutoCloseable] 句柄用于在生命周期结束时取消监听。
     */
    fun registerBinderLifecycleListener(onChanged: () -> Unit): AutoCloseable {
        val received = Shizuku.OnBinderReceivedListener { onChanged() }
        val dead = Shizuku.OnBinderDeadListener { onChanged() }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(received)
            Shizuku.addBinderDeadListener(dead)
        }
        return AutoCloseable {
            runCatching {
                Shizuku.removeBinderReceivedListener(received)
                Shizuku.removeBinderDeadListener(dead)
            }
        }
    }

    /**
     * 发起授权请求。**只负责把弹窗推出来**，结果由调用方通过
     * [Shizuku.addRequestPermissionResultListener] 收到 —— 弹窗里的按钮用户自己点。
     *
     * 未启动 / 未安装时调它没有任何意义（也不会弹窗），所以调用方必须先查 [status]。
     */
    fun requestPermission() {
        runCatching {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        }.onFailure {
            HostLog.e("requestPermission failed", it)
        }
    }

    /**
     * Shizuku 应用自己的启动 Intent。没有安装时返回 null。
     *
     * 只是**把它的界面推到前台** —— 「启动」按钮得用户自己按：
     * 那一步依赖无线调试的配对状态，应用替不了，也不该替。
     */
    fun launchIntent(context: Context): Intent? = runCatching {
        context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }.getOrNull()

    /**
     * 跳转到系统「开发者选项」界面（不可用时回退系统设置首页），方便用户开启无线调试。
     */
    fun developerOptionsIntent(context: Context): Intent {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (devIntent.resolveActivity(context.packageManager) != null) {
            devIntent
        } else {
            Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun openDeveloperOptions(context: Context): Boolean {
        val primary = developerOptionsIntent(context)
        if (runCatching { context.startActivity(primary) }.isSuccess) {
            return true
        }
        val fallback = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(fallback) }.isSuccess
    }

    /**
     * 服务端身份。只是给提示页用的展示信息 —— adb 与 root 两种模式的
     * 权限集合和"重启后要不要重新激活"不一样，值得让用户看见。
     */
    fun describeIdentity(): String {
        if (EmbeddedShellBridge.isAlive()) {
            return if (EmbeddedShellBridge.getDeliveredUid() == Process.ROOT_UID) {
                "内置 Root 授权（UID 0 / 免 Shizuku）"
            } else {
                "内置无线调试（shell / 免 Shizuku）"
            }
        }
        return runCatching {
            val uid = Shizuku.getUid()
            when {
                uid == 0 -> "root"
                uid == 2000 -> "adb（无线调试）"
                else -> "uid=$uid"
            }
        }.getOrDefault("未知")
    }

    fun isRootBinaryAvailable(): Boolean {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/vendor/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )
        if (candidates.any { File(it).canExecute() }) return true
        val pathEnv = System.getenv("PATH").orEmpty()
        return pathEnv.split(':')
            .filter { it.isNotBlank() }
            .any { dir -> File(dir, "su").canExecute() }
    }
}
