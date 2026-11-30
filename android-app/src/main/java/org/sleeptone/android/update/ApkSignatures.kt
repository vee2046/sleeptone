package org.sleeptone.android.update

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.cert.CertificateFactory
import java.util.zip.ZipFile

/**
 * 从 APK 文件里读出「这是谁签的名」。
 *
 * ## 为什么不用系统的 PackageManager
 *
 * 最省事的做法是 `PackageManager.getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)`，
 * 但这个方法实际上是让**系统进程**去读那个文件。更新包存在 App 自己的私有目录里
 * （`/data/user/0/<包名>/cache/updates/`），私有目录别的进程读不到，
 * 系统进程读不到 → 拿不到签名 → 只能拒绝安装。
 *
 * 所以这里自己解析 APK 文件——自己的文件自己当然读得到。
 *
 * ## 怎么找证书
 *
 * APK 的「签名块」（APK Signing Block）里按公开格式
 * （APK Signature Scheme v2 / v3，见 AOSP `apksig` 的 `docs/format.md`）
 * 记着签名证书。
 *
 * 这里不去逐层拆解那个嵌套结构（v2 签名块的字段一层套一层，很容易拆错），
 * 而是**在签名块里扫一遍，把所有能被 X.509 解析器认出来的证书挑出来**：
 * 用 `CertificateFactory` 真解析一遍才算数，认不出来的一律丢掉。
 *
 * 这样既稳又不误判：
 * - 拆错字段顺序 → 读不出证书（漏判，会拒绝安装，安全但体验差）
 * - 误把公钥当证书 → `CertificateFactory` 不认（公钥是 SubjectPublicKeyInfo，
 *   结构跟证书不一样，解析会失败）
 *
 * ## 纯 Kotlin，没有 Android 依赖
 *
 * 这样可以跑普通 JVM 单测，不用开模拟器。
 */
object ApkSignatures {

    /** ZIP 中央目录结束记录（EOCD）的魔数 */
    private const val EOCD_SIGNATURE = 0x06054b50L

    /** ZIP64 EOCD 定位器的魔数 */
    private const val ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064b50L

    /** 签名块末尾的固定标记 */
    private val BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    /** APK Signature Scheme v2 */
    private const val BLOCK_ID_V2 = 0x7109871aL

    /** APK Signature Scheme v3 */
    private const val BLOCK_ID_V3 = 0xf05368c0L

    /** APK Signature Scheme v3.1 */
    private const val BLOCK_ID_V31 = 0x1b93ad61L

    /**
     * 取出这个 APK 的签名证书（DER 编码的字节）。
     *
     * @return 空列表表示没读出来（文件不是 APK、没签名、格式不认识）
     */
    fun certificates(apk: File): List<ByteArray> {
        if (!apk.isFile) return emptyList()

        val fromBlock = try {
            RandomAccessFile(apk, "r").use { raf -> certificatesFromSigningBlock(raf) }
        } catch (e: Exception) {
            emptyList()
        }
        if (fromBlock.isNotEmpty()) return fromBlock

        // 只有 v1 签名（JAR 签名）的 APK：证书在 META-INF 目录下的 .RSA 文件里
        return certificatesFromV1(apk)
    }

    private fun certificatesFromSigningBlock(raf: RandomAccessFile): List<ByteArray> {
        val fileSize = raf.length()
        if (fileSize < 22) return emptyList()

        val eocd = findEocd(raf, fileSize) ?: return emptyList()
        val cdOffset = centralDirectoryOffset(raf, eocd) ?: return emptyList()
        val pairs = findSigningBlockPairs(raf, cdOffset) ?: return emptyList()

        val out = ArrayList<ByteArray>()
        for ((id, value) in pairs) {
            if (id != BLOCK_ID_V2 && id != BLOCK_ID_V3 && id != BLOCK_ID_V31) continue
            out += scanCertificates(value)
        }
        return out
    }

    /**
     * 在签名块内容里扫出所有 X.509 证书。
     *
     * 只认 DER 里 `0x30 0x82` 开头的长格式 SEQUENCE，
     * 而且必须能被 `CertificateFactory` 真的解析成一个证书。
     */
    private fun scanCertificates(block: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i + 4 <= block.size) {
            if (block[i] == 0x30.toByte() && block[i + 1] == 0x82.toByte()) {
                val len = ((block[i + 2].toInt() and 0xff) shl 8) or (block[i + 3].toInt() and 0xff)
                if (len > 0 && i + 4 + len <= block.size) {
                    val candidate = block.copyOfRange(i, i + 4 + len)
                    if (isX509Certificate(candidate)) {
                        out += candidate
                        i += 4 + len
                        continue
                    }
                }
            }
            i++
        }
        return out
    }

    /** 这段字节真的是一张 X.509 证书吗？ */
    private fun isX509Certificate(bytes: ByteArray): Boolean = try {
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) != null
    } catch (e: Exception) {
        false
    }

    /**
     * v1 签名（JAR 签名）的证书在 `META-INF` 目录下的 `.RSA` 文件里，是一段 PKCS#7。
     *
     * 现在很少用到（v2+ 才是主流），但老 APK 可能只有 v1。
     */
    private fun certificatesFromV1(apk: File): List<ByteArray> = try {
        ZipFile(apk).use { zip ->
            val out = ArrayList<ByteArray>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (!name.startsWith("META-INF/")) continue
                if (!(name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC"))) continue
                zip.getInputStream(entry).use { input ->
                    val certs = CertificateFactory.getInstance("X.509").generateCertificates(input)
                    for (c in certs) out += c.encoded
                }
            }
            out
        }
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * 从文件尾往前找 EOCD。
     *
     * EOCD 固定 22 字节，后面最多还能跟 65535 字节的注释，
     * 所以在这个范围内倒着扫就行。
     */
    private fun findEocd(raf: RandomAccessFile, fileSize: Long): Long? {
        val tailLength = minOf(fileSize, 22L + 65535L)
        val tail = ByteArray(tailLength.toInt())
        raf.seek(fileSize - tailLength)
        raf.readFully(tail)

        var i = tail.size - 22
        while (i >= 0) {
            if (u32(tail, i) == EOCD_SIGNATURE) return fileSize - tailLength + i
            i--
        }
        return null
    }

    /** 中央目录的起始偏移（在 EOCD 里） */
    private fun centralDirectoryOffset(raf: RandomAccessFile, eocd: Long): Long? {
        val raw = readU32(raf, eocd + 16)
        if (raw != 0xffffffffL) return raw

        // ZIP64：EOCD 前面有 ZIP64 EOCD 定位器
        val locator = eocd - 20
        if (locator < 0) return null
        if (readU32(raf, locator) != ZIP64_EOCD_LOCATOR_SIGNATURE) return null
        val zip64Eocd = readU64(raf, locator + 8)
        if (zip64Eocd < 0 || zip64Eocd + 48 > raf.length()) return null
        return readU64(raf, zip64Eocd + 48)
    }

    /**
     * 找签名块，返回里面所有 `(id, 内容)` 对。
     *
     * 签名块紧挨在中央目录前面，结构是：
     * ```
     * uint64 size        // 不含自己这个 8 字节
     * 若干 (uint64 长度, uint32 id, 内容)
     * uint64 size        // 跟前面那个一样
     * byte[16] "APK Sig Block 42"
     * ```
     */
    private fun findSigningBlockPairs(raf: RandomAccessFile, cdOffset: Long): List<Pair>? {
        val magicOffset = cdOffset - BLOCK_MAGIC.size
        if (magicOffset < 0) return null

        val magic = ByteArray(BLOCK_MAGIC.size)
        raf.seek(magicOffset)
        raf.readFully(magic)
        if (!magic.contentEquals(BLOCK_MAGIC)) return null

        // 倒数第二个 uint64 就是 size
        val sizeOffset = magicOffset - 8
        if (sizeOffset < 0) return null
        val size = readU64(raf, sizeOffset)
        if (size <= 0) return null

        // 整个块 = 开头的 uint64(8 字节) + size
        val start = cdOffset - 8 - size
        if (start < 0) return null
        // 自洽检查：开头的 uint64 必须等于 size，否则说明格式理解错了
        if (readU64(raf, start) != size) return null

        val pairsStart = start + 8
        val pairsEnd = sizeOffset
        if (pairsStart > pairsEnd) return null

        val out = ArrayList<Pair>()
        var p = pairsStart
        while (p + 12 <= pairsEnd) {
            val pairLength = readU64(raf, p)          // id + 内容的长度
            val id = readU32(raf, p + 8)
            val valueStart = p + 12
            val valueLength = pairLength - 4
            if (valueLength < 0) break
            if (valueStart + valueLength > pairsEnd) break
            val value = ByteArray(valueLength.toInt())
            raf.seek(valueStart)
            raf.readFully(value)
            out += Pair(id, value)
            p = valueStart + valueLength
        }
        return out
    }

    /** 一个 `(id, 内容)` 对 */
    private data class Pair(val id: Long, val value: ByteArray)

    // ---------------- 小工具：读小端整数 ----------------

    private fun u32(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xff) or
            ((buf[offset + 1].toLong() and 0xff) shl 8) or
            ((buf[offset + 2].toLong() and 0xff) shl 16) or
            ((buf[offset + 3].toLong() and 0xff) shl 24)

    private fun readU32(raf: RandomAccessFile, offset: Long): Long {
        if (offset < 0) return -1
        val buf = ByteArray(4)
        raf.seek(offset)
        raf.readFully(buf)
        return u32(buf, 0)
    }

    private fun readU64(raf: RandomAccessFile, offset: Long): Long {
        if (offset < 0) return -1
        val buf = ByteArray(8)
        raf.seek(offset)
        raf.readFully(buf)
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((buf[i].toLong() and 0xff) shl (8 * i))
        }
        return v
    }
}
