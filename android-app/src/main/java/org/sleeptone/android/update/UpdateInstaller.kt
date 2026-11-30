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
        val installed = installedSignatures(context)
        if (installed.isEmpty()) {
            Log.w(TAG, "取不到当前 App 的签名证书")
            return false
        }

        val candidate = candidateSignatures(context, apk)
        if (candidate.isEmpty()) {
            Log.w(TAG, "读不出安装包里的签名证书")
            return false
        }

        // 轮换密钥时新包的签名可能是旧证书之一，所以取交集
        val same = candidate.any { it in installed }
        if (!same) {
            Log.w(TAG, "签名不一致，拒绝安装：当前=${installed.size}个 候选=${candidate.size}个")
        }
        return same
    }

    /**
     * 当前已安装的这个 App 的签名证书（取 SHA-256 后的小写十六进制）。
     *
     * 用字符串而不是 `ByteArray` 做集合元素：`ByteArray` 的 `equals` 是
     * 「同一个对象」而不是「内容一样」，直接放集合里比永远不相等。
     */
    private fun installedSignatures(context: Context): Set<String> {
        val info = try {
            context.packageManager.getPackageInfo(context.packageName, signingFlags())
        } catch (e: Exception) {
            Log.e(TAG, "读当前包信息失败", e)
            null
        } ?: return emptySet()

        val out = LinkedHashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            // 当前签名 + 轮换历史（换了密钥但没换包名时，新包用的是新证书）
            signing.apkContentsSigners?.forEach { out += fingerprint(it.toByteArray()) }
            signing.signingCertificateHistory?.forEach { out += fingerprint(it.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.forEach { out += fingerprint(it.toByteArray()) }
        }
        return out
    }

    /**
     * 待安装 APK 里的签名证书。
     *
     * 优先自己解析文件（[ApkSignatures]）：更新包在 App 私有目录里，
     * 系统的 `getPackageArchiveInfo` 是让系统进程去读的，它读不到 → 拿不到签名。
     * 自己读自己的文件没问题。
     *
     * 自己解析不出来时，再退回系统的办法碰运气。
     */
    private fun candidateSignatures(context: Context, apk: File): Set<String> {
        val own = ApkSignatures.certificates(apk)
        if (own.isNotEmpty()) return own.map { fingerprint(it) }.toSet()

        Log.w(TAG, "自己解析签名失败，退回系统接口")
        val archive = try {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags())
        } catch (e: Exception) {
            Log.w(TAG, "系统读不到 APK 归档：${e.message}")
            null
        } ?: return emptySet()
        return signaturesOf(archive)
    }

    private fun signaturesOf(info: android.content.pm.PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val out = LinkedHashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            signing.apkContentsSigners?.forEach { out += fingerprint(it.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.forEach { out += fingerprint(it.toByteArray()) }
        }
        return out
    }

    /** 证书的 SHA-256，小写十六进制——用来当「指纹」比较 */
    private fun fingerprint(cert: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(cert)
        return digest.joinToString("") { "%02x".format(it) }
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
}
