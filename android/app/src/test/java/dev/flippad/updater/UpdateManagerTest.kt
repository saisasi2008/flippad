package dev.flippad.updater

import dev.flippad.data.UpdateMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class UpdateManagerTest {

    private val validHash = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val otherHash = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

    @Test
    fun parseSemverAcceptsValidStableTags() {
        assertEquals(Semver(1, 0, 3), parseSemver("1.0.3"))
        assertEquals(Semver(1, 0, 4), parseSemver("v1.0.4"))
        assertEquals(Semver(2, 10, 0), parseSemver("V2.10.0"))
        assertEquals(Semver(0, 0, 1), parseSemver("  v0.0.1  "))
    }

    @Test
    fun parseSemverRejectsPrereleaseAndMalformedTags() {
        val invalid = listOf(
            "",
            "   ",
            "vv1.0.4",
            "1.0",
            "1.0.3.4",
            "v1.0.4-alpha",
            "1.0.4-rc.1",
            "1.0.4+build.5",
            "01.2.3",
            "1.02.3",
            "-1.2.3",
            "abc",
            "999999999999999.0.0",
        )
        for (tag in invalid) {
            assertNull("Expected null for '$tag'", parseSemver(tag))
        }
    }

    @Test
    fun isNewerComparesSemverNumerically() {
        assertTrue(isNewer("1.0.4", "v1.0.3"))
        assertTrue(isNewer("v1.0.4", "1.0.3"))
        assertTrue(isNewer("1.10.0", "1.2.0"))
        assertTrue(isNewer("2.0.0", "1.99.99"))

        assertFalse(isNewer("v1.0.3", "1.0.3"))
        assertFalse(isNewer("1.0.2", "1.0.3"))
        assertFalse(isNewer("1.2.0", "1.10.0"))
        assertFalse(isNewer("v1.0.4-beta.1", "1.0.3"))
        assertFalse(isNewer("invalid", "1.0.3"))
        assertFalse(isNewer("1.0.4", "invalid"))
    }

    @Test
    fun parseSha256SumsHandlesStandardBinarySpacesAndCase() {
        val contentStandard = """
            # Checksums
            $otherHash  FlipPad-Rust-Setup-x64.exe
            $validHash  app-release.apk
        """.trimIndent()
        assertEquals(validHash, parseSha256Sums(contentStandard))

        val upper = validHash.uppercase()
        val contentBinary = "$upper *app-release.apk\r\n"
        assertEquals(validHash, parseSha256Sums(contentBinary))

        val contentTab = "$validHash\tapp-release.apk"
        assertEquals(validHash, parseSha256Sums(contentTab))

        val contentSingleSpace = "$validHash app-release.apk"
        assertEquals(validHash, parseSha256Sums(contentSingleSpace))
    }

    @Test
    fun parseSha256SumsFailsClosedOnMissingBadLengthOrDuplicates() {
        assertNull(parseSha256Sums(""))
        assertNull(parseSha256Sums("$otherHash  FlipPad-Rust-Setup-x64.exe"))
        assertNull(parseSha256Sums("${validHash.dropLast(1)}  app-release.apk")) // 63 hex chars
        assertNull(parseSha256Sums("${validHash}a  app-release.apk")) // 65 hex chars
        assertNull(parseSha256Sums("z${validHash.drop(1)}  app-release.apk")) // non-hex
        assertNull(parseSha256Sums("$validHash  app-release.apk\n$otherHash  app-release.apk")) // duplicate
        assertNull(parseSha256Sums("$validHash  app-release.apk\n$validHash  app-release.apk")) // duplicate identical
        assertNull(parseSha256Sums("$validHash  other-app-release.apk"))
    }

    @Test
    fun isAllowedUpdateUrlEnforcesExactGithubHttpsHosts() {
        val allowed = listOf(
            "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk",
            "https://github.com:443/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt",
            "https://objects.githubusercontent.com/github-production-release-asset-2e65be/abc?sp=r",
            "https://release-assets.githubusercontent.com/file.apk",
            "https://github-releases.githubusercontent.com/file.apk",
            "https://GITHUB.COM/saisasi2008/flippad/releases/latest",
        )
        for (url in allowed) {
            assertTrue("Expected allowed: $url", isAllowedUpdateUrl(url))
        }

        val blocked = listOf(
            "",
            "http://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk",
            "ftp://github.com/file.apk",
            "file:///tmp/app-release.apk",
            "https://api.github.com/repos/saisasi2008/flippad/releases/latest",
            "https://github.com.evil.com/app-release.apk",
            "https://evilgithub.com/app-release.apk",
            "https://sub.github.com/app-release.apk",
            "https://github.com./app-release.apk",
            "https://140.82.121.3/app-release.apk",
            "https://[::1]/app-release.apk",
            "https://user@github.com/app-release.apk",
            "https://github.com@evil.com/app-release.apk",
            "https://user:pass@github.com/app-release.apk",
            "https://github.com:8443/app-release.apk",
            "https://github.com:80/app-release.apk",
            "https://github.com\\@evil.com/app-release.apk",
            "https://evil.com/redirect?url=https://github.com/file.apk",
        )
        for (url in blocked) {
            assertFalse("Expected blocked: $url", isAllowedUpdateUrl(url))
        }

        assertTrue(isAllowedApiUrl(RELEASE_API_URL))
        assertFalse(isAllowedApiUrl("https://api.github.com.evil.com/repos/x/y"))
        assertFalse(isAllowedApiUrl("http://api.github.com/repos/x/y"))
        assertFalse(isAllowedApiUrl("https://user@api.github.com/repos/x/y"))
        assertTrue(isSafeReleaseUrl("https://github.com/saisasi2008/flippad/releases/tag/v1.0.4"))
        assertFalse(isSafeReleaseUrl("https://github.com/other/repo/releases/tag/v1.0.4"))
        assertFalse(isSafeReleaseUrl("http://github.com/saisasi2008/flippad/releases/tag/v1.0.4"))
    }

    @Test
    fun shouldAutoCheckRespectsModeAndCooldowns() {
        val t0 = 1_700_000_000_000L
        assertFalse(shouldAutoCheck(UpdateMode.MANUAL, 0L, t0))
        assertFalse(shouldAutoCheck(UpdateMode.MANUAL, t0 - 10 * NOTIFY_COOLDOWN_MS, t0))

        assertTrue(shouldAutoCheck(UpdateMode.NOTIFY_ONLY, 0L, t0))
        assertFalse(shouldAutoCheck(UpdateMode.NOTIFY_ONLY, t0, t0 + NOTIFY_COOLDOWN_MS - 1L))
        assertTrue(shouldAutoCheck(UpdateMode.NOTIFY_ONLY, t0, t0 + NOTIFY_COOLDOWN_MS))
        assertTrue(shouldAutoCheck(UpdateMode.NOTIFY_ONLY, t0, t0 + NOTIFY_COOLDOWN_MS + 60_000L))

        assertTrue(shouldAutoCheck(UpdateMode.AUTO_INSTALL, 0L, t0))
        assertFalse(shouldAutoCheck(UpdateMode.AUTO_INSTALL, t0, t0 + AUTO_COOLDOWN_MS - 1L))
        assertTrue(shouldAutoCheck(UpdateMode.AUTO_INSTALL, t0, t0 + AUTO_COOLDOWN_MS))
        assertTrue(shouldAutoCheck(UpdateMode.AUTO_INSTALL, t0, t0 + AUTO_COOLDOWN_MS + 60_000L))
    }

    @Test
    fun selectReleaseAssetsFiltersDraftPrereleaseAndSelectsExactAssets() {
        val valid = buildReleaseJson(
            tag = "v1.0.4",
            htmlUrl = "https://github.com/saisasi2008/flippad/releases/tag/v1.0.4",
            body = "x".repeat(MAX_RELEASE_NOTES_CHARS + 200),
            assets = listOf(
                asset("FlipPad-Rust-Setup-x64.exe", "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/FlipPad-Rust-Setup-x64.exe", 2_000_000L),
                asset(APK_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk", 12_345_678L),
                asset(CHECKSUMS_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt", 256L),
                asset(CHECKSUMS_SIG_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt.sig", 72L),
            ),
        )
        val picked = selectReleaseAssets(valid)
        assertNotNull(picked)
        assertEquals("1.0.4", picked!!.version)
        assertEquals("v1.0.4", picked.tagName)
        assertEquals(12_345_678L, picked.apkSize)
        assertTrue(picked.apkUrl.endsWith("/app-release.apk"))
        assertTrue(picked.checksumsUrl.endsWith("/SHA256SUMS.txt"))
        assertEquals(MAX_RELEASE_NOTES_CHARS, picked.releaseNotes.length)

        // Ignores draft & prerelease
        assertNull(selectReleaseAssets(buildReleaseJson(tag = "v1.0.4", draft = true)))
        assertNull(selectReleaseAssets(buildReleaseJson(tag = "v1.0.4", prerelease = true)))
        assertNull(selectReleaseAssets(buildReleaseJson(tag = "v1.0.4-rc1")))

        // Missing checksums or APK
        assertNull(
            selectReleaseAssets(
                buildReleaseJson(
                    tag = "v1.0.4",
                    assets = listOf(
                        asset(APK_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk", 1000L),
                    ),
                ),
            ),
        )

        // Disallowed host rejected
        assertNull(
            selectReleaseAssets(
                buildReleaseJson(
                    tag = "v1.0.4",
                    assets = listOf(
                        asset(APK_ASSET_NAME, "https://evil.example.com/app-release.apk", 1000L),
                        asset(CHECKSUMS_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt", 128L),
                    ),
                ),
            ),
        )

        // Oversized APK rejected
        assertNull(
            selectReleaseAssets(
                buildReleaseJson(
                    tag = "v1.0.4",
                    assets = listOf(
                        asset(APK_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk", MAX_APK_BYTES + 1L),
                        asset(CHECKSUMS_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt", 128L),
                    ),
                ),
            ),
        )

        // Untrusted html_url is sanitized to empty string rather than leaked into UI
        val badHtml = selectReleaseAssets(
            buildReleaseJson(tag = "v1.0.4", htmlUrl = "https://evil.example.com/release"),
        )
        assertNotNull(badHtml)
        assertEquals("", badHtml!!.releaseUrl)
    }

    @Test
    fun appOpenAndPopupSessionLogicRespectsCancelAndMode() {
        val t0 = 1_700_000_000_000L
        // Manual never checks on open
        assertFalse(shouldRunCheckOnAppOpen(UpdateMode.MANUAL, false, false, 0L, t0))
        // Checks once per launch session when cooldown passed
        assertTrue(shouldRunCheckOnAppOpen(UpdateMode.NOTIFY_ONLY, false, false, 0L, t0))
        assertFalse(shouldRunCheckOnAppOpen(UpdateMode.NOTIFY_ONLY, true, false, 0L, t0))
        // Auto respects cancelledForSession
        assertTrue(shouldRunCheckOnAppOpen(UpdateMode.AUTO_INSTALL, false, false, 0L, t0))
        assertFalse(shouldRunCheckOnAppOpen(UpdateMode.AUTO_INSTALL, false, true, 0L, t0))

        val release = selectReleaseAssets(buildReleaseJson(tag = "v1.0.4"))!!
        val avail = UpdateState.Available(release)
        assertTrue(shouldShowAvailablePopup(avail, dismissedVersion = null))
        assertFalse(shouldShowAvailablePopup(avail, dismissedVersion = "1.0.4"))
        assertTrue(shouldShowAvailablePopup(avail, dismissedVersion = "1.0.3"))
        assertFalse(shouldShowAvailablePopup(UpdateState.Idle, dismissedVersion = null))

        val dl = UpdateState.Downloading(release, 100L, 1000L)
        val countdown = UpdateState.Countdown(release, "/cache/updates/app-release.apk", validHash, 3)
        val perms = UpdateState.NeedsPermission(release, "/cache/updates/app-release.apk", validHash)
        assertTrue(shouldShowUpdatingPopup(dl, cancelledForSession = false))
        assertFalse(shouldShowUpdatingPopup(dl, cancelledForSession = true))
        assertTrue(shouldShowUpdatingPopup(countdown, cancelledForSession = false))
        assertFalse(shouldShowUpdatingPopup(countdown, cancelledForSession = true))
        assertTrue(shouldShowUpdatingPopup(perms, cancelledForSession = false))
        assertFalse(shouldShowUpdatingPopup(perms, cancelledForSession = true))
        assertFalse(shouldShowUpdatingPopup(avail, cancelledForSession = false))

        assertEquals(avail, resolveStateAfterCancel(dl))
        assertEquals(avail, resolveStateAfterCancel(countdown))
        assertEquals(avail, resolveStateAfterCancel(perms))
        assertEquals(UpdateState.Idle, resolveStateAfterCancel(UpdateState.Checking))
    }

    @Test
    fun copyStreamWithHashAndCancelAbortsOnCancelFlag() {
        val payload = ByteArray(40_000) { (it % 251).toByte() }
        val cancelled = AtomicBoolean(false)
        val out = ByteArrayOutputStream()
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            copyStreamWithHashAndCancel(
                input = ByteArrayInputStream(payload),
                output = out,
                digest = digest,
                maxBytes = MAX_APK_BYTES,
                cancelled = cancelled,
                onProgress = { bytes -> if (bytes >= 16 * 1024) cancelled.set(true) },
            )
            fail("Expected CancellationException when cancel flag flips true")
        } catch (_: CancellationException) {
            assertTrue(out.size() < payload.size)
        }
    }

    @Test
    fun preInstallCountdownTicksAndAbortsImmediatelyOnCancel() = runTest {
        val ticks = mutableListOf<Int>()
        val completed = runPreInstallCountdown(
            seconds = 3,
            cancelled = AtomicBoolean(false),
            onTick = { ticks.add(it) },
            delayFn = {},
        )
        assertTrue(completed)
        assertEquals(listOf(3, 2, 1), ticks)

        val cancelFlag = AtomicBoolean(false)
        val abortedTicks = mutableListOf<Int>()
        val completedAfterCancel = runPreInstallCountdown(
            seconds = 3,
            cancelled = cancelFlag,
            onTick = { rem ->
                abortedTicks.add(rem)
                if (rem == 2) cancelFlag.set(true)
            },
            delayFn = {},
        )
        assertFalse(completedAfterCancel)
        assertEquals(listOf(3, 2), abortedTicks)
    }

    @Test
    fun cleanupUpdatesDirRemovesOnlyFilesInsideUpdatesSubdir() {
        val tempRoot = java.nio.file.Files.createTempDirectory("flippad-cache-test").toFile()
        try {
            val sibling = java.io.File(tempRoot, "keep.txt").apply { writeText("keep") }
            val updatesDir = java.io.File(tempRoot, "updates").apply { mkdirs() }
            val apk = java.io.File(updatesDir, APK_ASSET_NAME).apply { writeText("apk") }
            val part = java.io.File(updatesDir, "app-release.apk.part").apply { writeText("part") }
            val nested = java.io.File(updatesDir, "nested").apply { mkdirs() }
            val nestedFile = java.io.File(nested, "tmp").apply { writeText("tmp") }

            UpdateManager.cleanupUpdatesDirIn(tempRoot)

            assertFalse(apk.exists())
            assertFalse(part.exists())
            assertFalse(nestedFile.exists())
            assertFalse(nested.exists())
            assertTrue(sibling.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun asset(name: String, url: String, size: Long): JSONObject =
        JSONObject()
            .put("name", name)
            .put("browser_download_url", url)
            .put("size", size)

    private fun buildReleaseJson(
        tag: String = "v1.0.4",
        draft: Boolean = false,
        prerelease: Boolean = false,
        htmlUrl: String = "https://github.com/saisasi2008/flippad/releases/tag/v1.0.4",
        body: String = "Bug fixes",
        assets: List<JSONObject> = listOf(
            asset(APK_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/app-release.apk", 4_000_000L),
            asset(CHECKSUMS_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt", 180L),
            asset(CHECKSUMS_SIG_ASSET_NAME, "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt.sig", 72L),
        ),
    ): JSONObject =
        JSONObject()
            .put("tag_name", tag)
            .put("draft", draft)
            .put("prerelease", prerelease)
            .put("html_url", htmlUrl)
            .put("body", body)
            .put("assets", JSONArray(assets))

    @Test
    fun verifyChecksumsSignatureAndMetadataEnforceContract6() {
        val kpGen = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }
        val kp = kpGen.generateKeyPair()
        val pubB64 = java.util.Base64.getEncoder().encodeToString(kp.public.encoded)
        val sums = """
            # flippad-product: flippad
            # flippad-version: 1.0.14
            # flippad-created: 2026-12-28T00:00:00Z
            # flippad-expires: 2027-03-28T00:00:00Z
            $validHash *app-release.apk
        """.trimIndent()
        val sumsBytes = sums.toByteArray(Charsets.UTF_8)
        val sig = java.security.Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(sumsBytes)
        }.sign()
        val sigB64 = java.util.Base64.getEncoder().encodeToString(sig).toByteArray(Charsets.US_ASCII)

        assertTrue(verifyChecksumsSignature(sumsBytes, sig, pubB64))
        assertTrue(verifyChecksumsSignature(sumsBytes, sigB64, pubB64))
        assertFalse(verifyChecksumsSignature(sumsBytes, sig, RELEASE_SIGNING_PUBKEY_SPKI_B64))
        assertFalse(verifyChecksumsSignature("$sums\n".toByteArray(Charsets.UTF_8), sig, pubB64))
        assertFalse(verifyChecksumsSignature(ByteArray(0), sig, pubB64))

        val nowMs = java.time.Instant.parse("2026-12-29T00:00:00Z").toEpochMilli()
        val expiredMs = java.time.Instant.parse("2027-03-29T00:00:00Z").toEpochMilli()
        assertTrue(validateSha256SumsMetadata(sums, "1.0.14", nowMs))
        assertFalse(validateSha256SumsMetadata(sums, "1.0.13", nowMs)) // rollback/mismatch
        assertFalse(validateSha256SumsMetadata(sums, "1.0.14", expiredMs)) // expired
        assertFalse(validateSha256SumsMetadata(sums.replace("flippad-product: flippad", "flippad-product: other"), "1.0.14", nowMs))
        assertFalse(validateSha256SumsMetadata("$validHash *app-release.apk", "1.0.14", nowMs)) // missing headers
    }

    @Test
    fun copyStreamWithHashProducesExpectedDigestAndRejectsOversize() {
        val payload = ByteArray(1024) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        val digest = MessageDigest.getInstance("SHA-256")
        copyStreamWithHashAndCancel(
            input = ByteArrayInputStream(payload),
            output = out,
            digest = digest,
            maxBytes = 2048L,
            cancelled = AtomicBoolean(false),
            onProgress = {},
        )
        val expected = MessageDigest.getInstance("SHA-256").digest(payload)
        assertTrue(java.security.MessageDigest.isEqual(expected, digest.digest()))

        try {
            copyStreamWithHashAndCancel(
                input = ByteArrayInputStream(payload),
                output = ByteArrayOutputStream(),
                digest = MessageDigest.getInstance("SHA-256"),
                maxBytes = 512L,
                cancelled = AtomicBoolean(false),
                onProgress = {},
            )
            fail("Expected exception when stream exceeds maxBytes")
        } catch (_: Exception) {
            // expected
        }
    }
}
