package com.qingke.desk.hosting

/**
 * Shell 参数安全转义与包名/组件名白名单校验工具。
 */
object ShellCommandSecurity {

    private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val ACTIVITY_CLASS_REGEX = Regex("^[A-Za-z0-9._$]+$")
    private val SIMPLE_TOKEN_REGEX = Regex("^[A-Za-z0-9._:/-]+$")

    /** 对任意 Shell 参数做单引号安全转义，避免 `$` 展开、空格分词或命令注入。 */
    fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /** 校验标准点分多段 Android 包名。 */
    fun isValidPackageName(packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || packageName.length > 256) return false
        return PACKAGE_NAME_REGEX.matches(packageName)
    }

    /** 校验合法的 Android Activity 类名（允许内部类 `$` 及相对 `.` 前缀）。 */
    fun isValidActivityName(activityName: String?): Boolean {
        if (activityName.isNullOrBlank() || activityName.length > 512) return false
        if (activityName.contains("..")) return false
        return ACTIVITY_CLASS_REGEX.matches(activityName)
    }

    /** 校验只含安全标识字符的字符串（如 authority、token、mainClass）。 */
    fun isSafeIdentifier(value: String?): Boolean {
        if (value.isNullOrBlank() || value.length > 512) return false
        if (value.contains("..")) return false
        return SIMPLE_TOKEN_REGEX.matches(value)
    }
}
