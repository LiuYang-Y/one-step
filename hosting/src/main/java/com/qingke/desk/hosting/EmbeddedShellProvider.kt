package com.qingke.desk.hosting

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * 接收由内置无线调试 `app_process`（UID 2000 / shell）回传的 [IHostShell] Binder。
 *
 * 安全边界：
 * 1. 仅放行调用方 UID 为 [Process.SHELL_UID]（2000）或 [Process.ROOT_UID]（0）的进程；
 * 2. 必须携带 [EmbeddedShellBridge.prepareLaunchToken] 生成的一次性 token。
 */
class EmbeddedShellProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callingUid = Binder.getCallingUid()
        if (callingUid != Process.SHELL_UID && callingUid != Process.ROOT_UID) {
            HostLog.w("EmbeddedShellProvider rejected call from uid=$callingUid")
            return Bundle().apply { putBoolean(KEY_OK, false) }
        }
        if (method != METHOD_DELIVER_BINDER) {
            return Bundle().apply { putBoolean(KEY_OK, false) }
        }
        val binder = extras?.getBinder(KEY_SHELL_BINDER)
        val ok = EmbeddedShellBridge.onBinderDelivered(arg, binder, callingUid)
        return Bundle().apply { putBoolean(KEY_OK, ok) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val METHOD_DELIVER_BINDER = "deliver_binder"
        const val KEY_SHELL_BINDER = "shell_binder"
        const val KEY_OK = "ok"
    }
}
