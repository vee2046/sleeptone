package org.sleeptone.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * APK 签名解析器的单元测试。
 *
 * 这块代码是「能不能自动升级」的关键：解析不出来就会拒绝安装，
 * 解析错了就会放行不该装的包。所以两种情况都要测到。
 *
 * 另外，如果系统属性 `sleeptone.test.apk` 指向一个真实的 APK，
 * 会顺带拿真包跑一遍——真包的签名块格式是权威标准。
 */
class ApkSignaturesTest {

    @Test
    fun readsCertificateOutOfSigningBlock() {
        val apk = writeFakeApk(buildSigningBlock(listOf(0x7109871aL to buildV2Value())))
        assertEquals(
            listOf(hex(TEST_CERT)),
            ApkSignatures.certificates(apk).map { hex(it) }
        )
    }

    @Test
    fun ignoresUnknownBlockIds() {
        // 签名块里有个不认识的 id（比如依赖信息块、填充块），v2 那个还是要能读出来
        val block = buildSigningBlock(
            listOf(
                0x12345678L to byteArrayOf(0x77),
                0x7109871aL to buildV2Value()
            )
        )
        val apk = writeFakeApk(block)
        assertEquals(
            listOf(hex(TEST_CERT)),
            ApkSignatures.certificates(apk).map { hex(it) }
        )
    }

    @Test
    fun blockWithoutCertificateYieldsNothing() {
        val apk = writeFakeApk(buildSigningBlock(listOf(0x7109871aL to ByteArray(64) { 0x11 })))
        assertTrue(ApkSignatures.certificates(apk).isEmpty())
    }

    @Test
    fun garbageFileYieldsNothing() {
        val file = File.createTempFile("not-an-apk", ".bin")
        file.writeBytes(ByteArray(500) { it.toByte() })
        assertTrue(ApkSignatures.certificates(file).isEmpty())
    }

    @Test
    fun missingFileYieldsNothing() {
        assertTrue(ApkSignatures.certificates(File("/no/such/file.apk")).isEmpty())
    }

    @Test
    fun truncatedApkIsNotMistakenForACompleteOne() {
        // 下载中断留下的半截文件必须被认出来，
        // 否则下载器会把它当成「已经下好的包」直接拿去安装。
        val path = System.getProperty("sleeptone.test.apk")
            ?: System.getenv("SLEEPTONE_TEST_APK")
            ?: return
        val original = File(path)
        if (!original.isFile) return

        val bytes = original.readBytes()
        val half = File.createTempFile("truncated", ".apk")
        try {
            half.writeBytes(bytes.copyOf(bytes.size / 2))
            assertTrue(
                "半截 APK 不应该被解析出证书",
                ApkSignatures.certificates(half).isEmpty()
            )
        } finally {
            half.delete()
        }
    }

    @Test
    fun realApkIsParsedWhenProvided() {
        val path = System.getProperty("sleeptone.test.apk")
            ?: System.getenv("SLEEPTONE_TEST_APK")
            ?: return
        val file = File(path)
        if (!file.isFile) return
        val certs = ApkSignatures.certificates(file)
        assertTrue("真实 APK 里应该能读出至少一个证书", certs.isNotEmpty())
        for (c in certs) {
            assertTrue("证书应该是 DER 结构", c.size > 100 && c[0] == 0x30.toByte())
        }
    }

    // ---------------- 造测试用的 APK ----------------

    /** 写一个只有签名块的假 APK：内容 + 签名块 + 假中央目录 + EOCD */
    private fun writeFakeApk(signingBlock: ByteArray): File {
        val prefix = ByteArray(64) { it.toByte() }
        val centralDirectory = ByteArray(32) { 0x11 }
        val cdOffset = prefix.size + signingBlock.size

        val eocd = ByteArray(22)
        writeU32(eocd, 0, 0x06054b50)          // EOCD 魔数
        writeU16(eocd, 8, centralDirectory.size)
        writeU16(eocd, 10, centralDirectory.size)
        writeU32(eocd, 16, cdOffset)            // 中央目录起始位置

        val file = File.createTempFile("fake", ".apk")
        file.writeBytes(prefix + signingBlock + centralDirectory + eocd)
        file.deleteOnExit()
        return file
    }

    /**
     * 造一个签名块。
     *
     * 结构（见 AOSP `apksig` 的格式文档）：
     * ```
     * uint64 size          // 不含自己，含末尾的 size 和 16 字节标记
     * 若干 (uint64 长度, uint32 id, 内容)
     * uint64 size
     * byte[16] "APK Sig Block 42"
     * ```
     */
    private fun buildSigningBlock(pairs: List<Pair<Long, ByteArray>>): ByteArray {
        val pairsBytes = concat(*pairs.map { (id, value) ->
            val pair = ByteArray(8 + 4 + value.size)
            writeU64(pair, 0, (4 + value.size).toLong())   // 长度只算 id + 内容
            writeU32(pair, 8, id)
            value.copyInto(pair, 12)
            pair
        }.toTypedArray())
        val size = (pairsBytes.size + 8 + 16).toLong()
        val block = ByteArray(8 + pairsBytes.size + 8 + 16)
        writeU64(block, 0, size)
        pairsBytes.copyInto(block, 8)
        writeU64(block, 8 + pairsBytes.size, size)
        "APK Sig Block 42".toByteArray(Charsets.US_ASCII).copyInto(block, 8 + pairsBytes.size + 8)
        return block
    }

    /**
     * 造一段 v2 签名块的内容。
     *
     * 里面的嵌套结构跟真包保持一致（摘要 → 证书 → 属性），
     * 这样测试才有意义：真包能不能被扫出来，靠的就是这段结构。
     */
    private fun buildV2Value(): ByteArray {
        val digest = ByteArray(32) { 0x42 }
        val digests = ByteArray(4 + 4 + digest.size)
        writeU32(digests, 0, digest.size)
        writeU32(digests, 4, 0x0103)          // RSASSA-PSS
        digest.copyInto(digests, 8)

        val certs = ByteArray(4 + TEST_CERT.size)
        writeU32(certs, 0, TEST_CERT.size)
        TEST_CERT.copyInto(certs, 4)

        val signedData = ByteArray(4 + digests.size + 4 + certs.size + 4)
        var p = 0
        writeU32(signedData, p, digests.size); p += 4 + digests.size
        writeU32(signedData, p, certs.size); p += 4
        certs.copyInto(signedData, p); p += certs.size
        writeU32(signedData, p, 0)            // 没有附加属性

        val signer = ByteArray(4 + signedData.size + 4 + 4)
        var q = 0
        writeU32(signer, q, signedData.size); q += 4
        signedData.copyInto(signer, q); q += signedData.size
        writeU32(signer, q, 0)                // 没有签名值
        writeU32(signer, q + 4, 0)            // 没有公钥

        val value = ByteArray(4 + signer.size)
        writeU32(value, 0, signer.size)
        signer.copyInto(value, 4)
        return value
    }

    // ---------------- 小工具 ----------------

    /**
     * 字节转十六进制字符串。
     *
     * 不能直接比 `ByteArray`——`ByteArray.equals` 比的是「同一个对象」，
     * 不是「内容一样」，直接比永远不相等。
     */
    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var offset = 0
        for (part in parts) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }

    private fun writeU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xff).toByte()
        buf[offset + 1] = ((value shr 8) and 0xff).toByte()
    }

    private fun writeU32(buf: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 4) {
            buf[offset + i] = ((value shr (8 * i)) and 0xff).toByte()
        }
    }

    private fun writeU32(buf: ByteArray, offset: Int, value: Int) = writeU32(buf, offset, value.toLong())

    private fun writeU64(buf: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            buf[offset + i] = ((value shr (8 * i)) and 0xff).toByte()
        }
    }

    companion object {
        /**
         * 一张真的 X.509 证书（自签名的测试用证书）。
         *
         * 必须是真的证书：解析器会用 `CertificateFactory` 校验，
         * 假字节过不了这一关。
         */
        private val TEST_CERT: ByteArray by lazy {
            Base64.getDecoder().decode(
                "MIIC1TCCAb2gAwIBAgIIPM23myynpNwwDQYJKoZIhvcNAQELBQAwGTEXMBUGA1UEAxMOU2xlZXBUb25lIFRlc3QwHhcNMjYx" +
                    "MTMwMDIwODQ1WhcNMzYxMTI3MDIwODQ1WjAZMRcwFQYDVQQDEw5TbGVlcFRvbmUgVGVzdDCCASIwDQYJKoZIhvcNAQEBBQAD" +
                    "ggEPADCCAQoCggEBAKbJDXslIcw8bI5CYuQp0sQXcSO8Qn56LVZBMpKzA9c7xs9yyP7B9LkVrVJ85h8XqbmnB79QeBRmb2Tv" +
                    "WGqzD/FT6cjnBhv+L8lrXxi0QaQWiI34xvmo4EHhWOfH+O+5pmc8747XQsh3sozxTRmd/BxeVW9qQ43Glbmidf40EafEWeif" +
                    "+tmXnisD1OG4RWDxdlOjnaTXR5fHSFqcJTeYeDBvpOtwBOWF4hi32LTGG1WI95/Ngc2fV2FfcD66bsnIB+0c+wsnJ27Vjxaz" +
                    "A1y9e5798bsEwLqrb4QLcmEFm8hGupJlpmPwtW2oJeLfsyZ4HDWCSkzYT0fyB0nL40kdjkUCAwEAAaMhMB8wHQYDVR0OBBYE" +
                    "FHWZEaDX8MPgOrwn/3gdBPl6BXV1MA0GCSqGSIb3DQEBCwUAA4IBAQAVdKC21EJhI0SXdK6ntISC8Wq5i6edkV/cs+AAYosO" +
                    "dIPXVK6njGh1XCwOmNoZOL2og89OqFOhRz6R6EpYy0uVgWRHwi1PNbQBKGijJbfpZkGKxjhknwbngoZq0V0+Esli49IvCII2" +
                    "QlbZhML+E7qbxqRNxF1wii+Hgbi7zjJexOK16tihNINC/iWDHe/egDDtc9JDb6Va6IqumnKfjMUWO9sAERKFntP066u5Ksyz" +
                    "QvcHWL+zpnQOrN76AohJjAnwbL0HbmkQzilLgimcot0zvDpsNjByZNIus+JeimDc9hvgGcj/soRQH2nyeLaReh8+tMrbweCK" +
                    "6+Rhx+EsVOxP"
            )
        }
    }
}
