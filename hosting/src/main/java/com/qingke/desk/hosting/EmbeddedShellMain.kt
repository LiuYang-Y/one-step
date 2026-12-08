package com.qingke.desk.hosting

import android.content.AttributionSource
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

/**
 * 由本机无线调试 ADB 通过 `app_process` 启动的 UID 2000（shell）入口。
 *
 * 参数：`args[0] = hostPackageName`, `args[1] = providerAuthority`, `args[2] = launchToken`
 */
object EmbeddedShellMain {

    @JvmStatic
    fun main(args: Array<String>) {
        System.err.println("EmbeddedShellMain: starting uid=${Process.myUid()} sdk=${Build.VERSION.SDK_INT}")
        System.err.flush()

        if (args.size < 3) {
            System.err.println("EmbeddedShellMain: expected 3 args (pkg, authority, token)")
            System.err.flush()
            exitProcess(1)
        }
        val hostPackage = args[0]
        val authority = args[1]
        val token = args[2]
        val userId = args.getOrNull(3)?.toIntOrNull() ?: 0

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
                .onFailure { System.err.println("HiddenApiBypass failed: ${it.message}") }
        }

        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()

        val systemContext = prepareSystemContext()
        val service = if (systemContext != null) {
            HostShellService(systemContext)
        } else {
            HostShellService()
        }
        service.setHostAppPackage(hostPackage)

        val delivered = deliverBinderToHost(hostPackage, authority, token, userId, service.asBinder())
        if (!delivered) {
            System.err.println("EmbeddedShellMain: failed to deliver binder to $authority")
            System.err.flush()
            exitProcess(1)
        }

        println("ONE_STEP_SHELL_READY uid=${Process.myUid()}")
        System.out.flush()
        Looper.loop()
    }

    private fun prepareSystemContext(): Context? {
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            var activityThread = atClass.getMethod("currentActivityThread").invoke(null)
            if (activityThread == null) {
                activityThread = runCatching {
                    val ctor = atClass.getDeclaredConstructor().apply { isAccessible = true }
                    val instance = ctor.newInstance()
                    atClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, instance)
                    runCatching {
                        atClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(instance, true)
                    }
                    instance
                }.getOrNull() ?: runCatching {
                    atClass.getMethod("systemMain").invoke(null)
                }.getOrNull()
            }
            activityThread?.let {
                atClass.getMethod("getSystemContext").invoke(it) as? Context
            }
        }.onFailure { t ->
            System.err.println("prepareSystemContext failed: ${t.javaClass.simpleName}: ${t.message}")
            System.err.flush()
        }.getOrNull()
    }

    private fun deliverBinderToHost(
        hostPackage: String,
        authority: String,
        token: String,
        userId: Int,
        serviceBinder: IBinder,
    ): Boolean {
        return try {
            val am = getActivityManager() ?: run {
                System.err.println("EmbeddedShellMain: ActivityManager unavailable")
                return false
            }
            val binderToken = Binder()
            val holder = getContentProviderExternal(am, authority, binderToken, userId)
                ?: (if (userId != 0) getContentProviderExternal(am, authority, binderToken, 0) else null)
                ?: run {
                System.err.println("EmbeddedShellMain: getContentProviderExternal($authority) returned null")
                return false
            }
            val providerField = holder.javaClass.fields.firstOrNull { it.name == "provider" }
                ?: holder.javaClass.declaredFields.firstOrNull { it.name == "provider" }?.apply { isAccessible = true }
            val provider = providerField?.get(holder) ?: run {
                System.err.println("EmbeddedShellMain: holder.provider is null")
                return false
            }

            val extras = Bundle().apply {
                putBinder(EmbeddedShellProvider.KEY_SHELL_BINDER, serviceBinder)
            }
            val result = invokeProviderCall(provider, hostPackage, authority, token, extras)
            val ok = result?.getBoolean(EmbeddedShellProvider.KEY_OK, false) == true
            if (!ok) {
                System.err.println("EmbeddedShellMain: provider.call returned ok=$ok result=$result")
            }
            ok
        } catch (t: Throwable) {
            t.printStackTrace(System.err)
            System.err.flush()
            false
        }
    }

    private fun getActivityManager(): Any? {
        // 优先通过 ServiceManager.getService("activity") + IActivityManager$Stub.asInterface，
        // 在纯 app_process（未初始化 ActivityThread）下最稳定。
        val fromSm = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "activity") as? IBinder
                ?: return@runCatching null
            val stubClass = Class.forName("android.app.IActivityManager\$Stub")
            stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.onFailure {
            System.err.println("ServiceManager.getService(activity) failed: ${it.message}")
        }.getOrNull()
        if (fromSm != null) return fromSm

        return runCatching {
            val amClass = Class.forName("android.app.ActivityManager")
            amClass.getMethod("getService").invoke(null)
        }.onFailure {
            System.err.println("ActivityManager.getService() failed: ${it.message}")
        }.getOrNull()
    }

    private fun getContentProviderExternal(am: Any, authority: String, token: IBinder, userId: Int): Any? {
        val methods = am.javaClass.methods.filter { it.name == "getContentProviderExternal" }
        for (m in methods.sortedBy { it.parameterTypes.size }) {
            val params = m.parameterTypes
            try {
                val res = when (params.size) {
                    4 -> m.invoke(am, authority, userId, token, "*cmd*")
                    3 -> m.invoke(am, authority, userId, token)
                    else -> null
                }
                if (res != null) return res
            } catch (ite: InvocationTargetException) {
                System.err.println("getContentProviderExternal(${params.size}) target threw:")
                ite.targetException?.printStackTrace(System.err)
            } catch (t: Throwable) {
                System.err.println("getContentProviderExternal(${params.size}) threw: ${t.message}")
            }
        }
        return null
    }

    private fun invokeProviderCall(
        provider: Any,
        hostPackage: String,
        authority: String,
        token: String,
        extras: Bundle,
    ): Bundle? {
        val method = EmbeddedShellProvider.METHOD_DELIVER_BINDER
        val callMethods = provider.javaClass.methods
            .filter { it.name == "call" }
            .sortedBy { m ->
                val p = m.parameterTypes
                when {
                    p.size == 5 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && p[0] == AttributionSource::class.java -> 0
                    p.size == 6 && p[0] == String::class.java -> 1
                    p.size == 5 && p[0] == String::class.java -> 2
                    p.size == 4 && p[0] == String::class.java -> 3
                    else -> 4
                }
            }
        val callerPkg = if (Process.myUid() == Process.ROOT_UID) "android" else "com.android.shell"
        for (m in callMethods) {
            val params = m.parameterTypes
            try {
                val res = when {
                    params.size == 5 &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        params[0] == AttributionSource::class.java -> {
                        val attr = AttributionSource.Builder(Process.myUid())
                            .setPackageName(callerPkg)
                            .build()
                        m.invoke(provider, attr, authority, method, token, extras) as? Bundle
                    }
                    params.size == 6 && params[0] == String::class.java -> {
                        m.invoke(provider, callerPkg, null, authority, method, token, extras) as? Bundle
                    }
                    params.size == 5 && params[0] == String::class.java -> {
                        m.invoke(provider, callerPkg, authority, method, token, extras) as? Bundle
                    }
                    params.size == 4 && params[0] == String::class.java -> {
                        m.invoke(provider, hostPackage, method, token, extras) as? Bundle
                    }
                    else -> null
                }
                if (res != null) return res
            } catch (ite: InvocationTargetException) {
                System.err.println("IContentProvider.call(${params.size}) target threw:")
                ite.targetException?.printStackTrace(System.err)
            } catch (t: Throwable) {
                System.err.println("IContentProvider.call(${params.size}) threw: ${t.message}")
            }
        }
        return null
    }
}
