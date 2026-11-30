package org.sleeptone.android.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/**
 * 安装下载好的新版本。
 *
 * ## 安装前一定要验签名
 *
 * 更新包来自 GitHub Release。只要有人能往仓库里发一个 Release，
 * 理论上就能让用户装上一个来路不明的 APK。
 *
 * 这里的做法是：**下载下来的 APK，签名必须和当前已安装的这个 App 一模一样**，
 * 不一致就拒绝安装。仓库里那把密钥是公开的（为了让本地编译的包和
 * Release 上的包能互相覆盖安装），公开不等于谁都能发 Release——
 * 但公开的钥匙确实意味着「别人做的包」和「我们做的包」签名相同，
 * 所以 App 端这道校验是最后一道防线，不能省。
 */
object UpdateInstaller {

    private const val TAG = "SleepTone/Update"

    /** Android 8+ 要先允许「安装未知来源应用」 */
    fun canInstallPackages(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    /** 跳到系统设置里打开「允许安装未知来源应用」 */
    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "打开安装权限设置失败", e)
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /**
     * 校验 APK 的签名和当前已安装的 App 是否一致。
     *
     * @return true 表示是同一个发布者签的，可以安全安装
     */
    fun hasSameSignature(context: Context, apk: File): Boolean {
        val installed = signaturesOf(
            context.packageManager.getPackageInfo(
                context.packageName,
                signingFlags()
            )
        ) ?: return false

        val candidate = signaturesOf(
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags())
        ) ?: return false

        if (installed.isEmpty() || candidate.isEmpty()) return false
        return installed.toSet() == candidate.toSet()
    }

    /**
     * 拉起系统安装界面。
     *
     * @return null 表示成功，字符串表示失败原因
     */
    fun install(context: Context, apk: File): String? {
        if (!apk.exists()) return "安装包不见了，请重新下载"
        if (!hasSameSignature(context, apk)) {
            return "这个安装包的签名和当前 App 不一致，已拒绝安装（可能是第三方改过的包）"
        }
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apk
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            null
        } catch (e: Exception) {
            Log.e(TAG, "拉起安装界面失败", e)
            "打不开安装界面：${e.message ?: "未知错误"}"
        }
    }

    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    /** 取签名证书的字节集合；取不到返回 null */
    private fun signaturesOf(info: android.content.pm.PackageInfo?): Set<ByteArray>? {
        if (info == null) return null
        val out = HashSet<ByteArray>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return null
            signing.apkContentsSigners?.forEach { out.add(it.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.forEach { out.add(it.toByteArray()) }
        }
        return out
    }
}
