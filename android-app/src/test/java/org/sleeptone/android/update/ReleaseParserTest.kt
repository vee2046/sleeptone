package org.sleeptone.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本解析的单元测试。
 *
 * 这部分是「自动更新」里最容易出错的地方：
 * 附件名解析错了 → 拿到的版本号是错的 → 该更新的时候不更新，
 * 或者不该更新的时候乱更新。所以单独拆出来测。
 */
class ReleaseParserTest {

    @Test
    fun parsesStandardAssetName() {
        val v = ReleaseParser.parseAssetName("sleeptone-v0.2.0-2.apk")
        assertEquals(AppVersion("0.2.0", 2), v)
    }

    @Test
    fun parsesMultiDigitVersionAndBuild() {
        val v = ReleaseParser.parseAssetName("sleeptone-v1.10.3-42.apk")
        assertEquals(AppVersion("1.10.3", 42), v)
    }

    @Test
    fun rejectsNonApkAssets() {
        assertNull(ReleaseParser.parseAssetName("sleeptone-release.json"))
        assertNull(ReleaseParser.parseAssetName("sleeptone-v0.2.0-2.zip"))
        assertNull(ReleaseParser.parseAssetName("other-v1.0.0-1.apk"))
        assertNull(ReleaseParser.parseAssetName("sleeptone-v0.2.0.apk"))
        assertNull(ReleaseParser.parseAssetName(""))
    }

    @Test
    fun picksAssetWithHighestBuildNumber() {
        val assets = listOf(
            AssetInfo("sleeptone-v0.2.0-2.apk", "https://x/2.apk", 100),
            AssetInfo("sleeptone-v0.3.0-3.apk", "https://x/3.apk", 200),
            AssetInfo("sleeptone-v0.2.1-9.apk", "https://x/9.apk", 300),
            AssetInfo("sleeptone-release.json", "https://x/r.json", 10)
        )
        val picked = ReleaseParser.pickApkAsset(assets)
        assertEquals("sleeptone-v0.2.1-9.apk", picked?.name)
    }

    @Test
    fun picksNothingWhenThereIsNoApk() {
        assertNull(ReleaseParser.pickApkAsset(emptyList()))
        assertNull(ReleaseParser.pickApkAsset(listOf(AssetInfo("readme.md", "u", 1))))
    }

    @Test
    fun parsesReleaseManifestJson() {
        val json = """
            { "version_name": "0.2.0", "version_code": 2, "apk_asset": "sleeptone-v0.2.0-2.apk" }
        """.trimIndent()
        assertEquals(AppVersion("0.2.0", 2), ReleaseParser.parseManifestJson(json))
    }

    @Test
    fun manifestJsonWithoutVersionYieldsNull() {
        assertNull(ReleaseParser.parseManifestJson("{}"))
        assertNull(ReleaseParser.parseManifestJson("not json"))
    }

    @Test
    fun newerIsComparedByBuildNumberNotName() {
        val current = AppVersion("0.2.0", 2)
        assertTrue(AppVersion("0.3.0", 3).isNewerThan(current))
        assertTrue(AppVersion("0.9.9", 9).isNewerThan(current))
        // 名字更大但构建号更小 → 不算更新
        assertFalse(AppVersion("0.3.0", 1).isNewerThan(current))
        assertFalse(current.isNewerThan(current))
    }

    @Test
    fun repoMustLookLikeOwnerSlashRepo() {
        assertTrue(UpdateChecker.isRepoConfigured("vee2046/sleeptone"))
        assertFalse(UpdateChecker.isRepoConfigured(""))
        assertFalse(UpdateChecker.isRepoConfigured("OWNER/REPO"))
        assertFalse(UpdateChecker.isRepoConfigured("no-slash"))
        assertFalse(UpdateChecker.isRepoConfigured("a/b/c"))
    }

    @Test
    fun markdownNotesAreRenderedAsPlainText() {
        val md = """
            ## 下载

            - Android：`sleeptone-v0.2.0-2.apk`
            - SHA-256：`abc123`

            **Full Changelog**: https://github.com/vee2046/sleeptone/commits/v0.2.0
        """.trimIndent()
        val text = ReleaseParser.toPlainText(md)
        // 标题的 # 被去掉，但文字还在
        assertTrue(text.contains("下载"))
        assertFalse(text.contains("##"))
        // 列表符号变成中文圆点
        assertTrue(text.contains("· Android：") || text.contains("· Android:"))
        assertFalse(text.contains("- Android"))
        // 反引号被去掉，文件名还在
        assertTrue(text.contains("sleeptone-v0.2.0-2.apk"))
        assertFalse(text.contains("`"))
        // 加粗标记被去掉
        assertTrue(text.contains("Full Changelog"))
        assertFalse(text.contains("**"))
    }

    @Test
    fun plainTextNotesSurviveUnchanged() {
        val plain = "修了几个小问题。"
        assertEquals(plain, ReleaseParser.toPlainText(plain))
    }
}
