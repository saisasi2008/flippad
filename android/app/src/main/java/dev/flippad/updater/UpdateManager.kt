package dev.flippad.updater

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.flippad.BuildConfig
import dev.flippad.data.FlipPadPrefs
import dev.flippad.data.UpdateMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

const val RELEASE_API_URL = "https://api.github.com/repos/saisasi2008/flippad/releases/latest"
const val RELEASE_PAGE_PREFIX = "https://github.com/saisasi2008/flippad/"
const val APK_ASSET_NAME = "app-release.apk"
const val CHECKSUMS_ASSET_NAME = "SHA256SUMS.txt"
const val CHECKSUMS_SIG_ASSET_NAME = "SHA256SUMS.txt.sig"

// Pinned ECDSA P-256 (SPKI DER, base64) public key matching windows-companion-rs/src/updater.rs:60.
// Fingerprint: E7:9C:5D:E7:D3:DF:0C:0B.
const val RELEASE_SIGNING_PUBKEY_SPKI_B64 =
    "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBAGGjGI04VrXnaAR8xz7MwPqJ7v6MkEzMsF16sQXlz2C4TU1lhpF/njMn2R8ePq8KjghWYfgnun5CXginPrVmA=="
const val EXPECTED_RELEASE_PRODUCT = "flippad"

const val MAX_API_BYTES = 512 * 1024
const val MAX_CHECKSUMS_BYTES = 64 * 1024
const val MAX_CHECKSUMS_SIG_BYTES = 4 * 1024
const val MAX_APK_BYTES = 128L * 1024L * 1024L
const val MAX_RELEASE_NOTES_CHARS = 1200

const val NOTIFY_COOLDOWN_MS = 24L * 60L * 60L * 1000L
const val AUTO_COOLDOWN_MS = 12L * 60L * 60L * 1000L
const val PRE_INSTALL_COUNTDOWN_SECONDS = 3

private const val MAX_REDIRECTS = 5
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 20_000
private const val BUFFER_BYTES = 16 * 1024
private const val UPDATES_SUBDIR = "updates"
private const val PART_FILE_NAME = "app-release.apk.part"

private val ALLOWED_DOWNLOAD_HOSTS = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
)
private val ALLOWED_API_HOST = "api.github.com"

private val SEMVER_REGEX = Regex("""^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$""")
private val SHA256_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})[ \t]+\*?(.+?)$""")
private val IPV4_LITERAL_REGEX = Regex("""^[0-9.]+$""")

data class Semver(val major: Int, val minor: Int, val patch: Int) : Comparable<Semver> {
    override fun compareTo(other: Semver): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"
}

data class ReleaseAssets(
    val version: String,
    val tagName: String,
    val apkUrl: String,
    val apkSize: Long,
    val checksumsUrl: String,
    val checksumsSigUrl: String = "",
    val releaseUrl: String,
    val releaseNotes: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedAtMs: Long) : UpdateState
    data class Available(val release: ReleaseAssets) : UpdateState
    data class Downloading(
        val release: ReleaseAssets,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : UpdateState {
        val progress: Float?
            get() = if (totalBytes > 0L) {
                (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class Verifying(val release: ReleaseAssets) : UpdateState
    data class Countdown(
        val release: ReleaseAssets,
        val apkPath: String,
        val sha256: String,
        val secondsRemaining: Int,
    ) : UpdateState

    data class Ready(val release: ReleaseAssets, val apkPath: String, val sha256: String) : UpdateState
    data class NeedsPermission(val release: ReleaseAssets, val apkPath: String, val sha256: String) : UpdateState
    data class Error(val message: String, val release: ReleaseAssets? = null) : UpdateState
}

/**
 * Strictly parses a stable semver tag (`major.minor.patch` with optional single leading `v`/`V`).
 * Rejects prereleases, build metadata, leading zeros, negative values, and integer overflow.
 */
fun parseSemver(raw: String): Semver? {
    val trimmed = raw.trim()
    val body = when {
        trimmed.startsWith('v') || trimmed.startsWith('V') -> trimmed.substring(1)
        else -> trimmed
    }
    val match = SEMVER_REGEX.matchEntire(body) ?: return null
    val major = match.groupValues[1].toIntOrNull() ?: return null
    val minor = match.groupValues[2].toIntOrNull() ?: return null
    val patch = match.groupValues[3].toIntOrNull() ?: return null
    return Semver(major, minor, patch)
}

/** Returns `true` strictly when both tags are valid stable semver strings and remote > current. */
fun isNewer(remoteTag: String, currentVersion: String): Boolean {
    val remote = parseSemver(remoteTag) ?: return false
    val current = parseSemver(currentVersion) ?: return false
    return remote > current
}

/**
 * Parses `SHA256SUMS.txt` and returns the lowercase 64-hex SHA-256 digest matching [targetFileName].
 * Fails closed (`null`) on missing, malformed, or duplicate entries.
 */
fun parseSha256Sums(content: String, targetFileName: String = APK_ASSET_NAME): String? {
    var matchedHash: String? = null
    for (rawLine in content.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith('#')) continue
        val sep = line.indexOfFirst { it == ' ' || it == '\t' }
        if (sep <= 0) continue
        val fileName = line.substring(sep).trimStart(' ', '\t').removePrefix("*")
        if (fileName == targetFileName) {
            if (matchedHash != null) return null // Duplicate entry — ambiguous, fail closed.
            val match = SHA256_LINE_REGEX.matchEntire(line) ?: return null // Malformed hash for target — fail closed.
            matchedHash = match.groupValues[1].lowercase(Locale.ROOT)
        }
    }
    return matchedHash
}

/**
 * Validates that [rawUrl] is strictly `https://`, port unset or 443, zero userinfo, non-IP host,
 * and exact match against the allowed GitHub download hosts.
 */
fun isAllowedUpdateUrl(rawUrl: String): Boolean =
    isAllowedHttpsUrlForHosts(rawUrl, ALLOWED_DOWNLOAD_HOSTS)

/** Validates the hardcoded GitHub Releases API host (`api.github.com`) with the same strict rules. */
fun isAllowedApiUrl(rawUrl: String): Boolean =
    isAllowedHttpsUrlForHosts(rawUrl, setOf(ALLOWED_API_HOST))

private fun isAllowedHttpsUrlForHosts(rawUrl: String, allowedHosts: Set<String>): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.any { it <= ' ' || it == '\\' }) return false
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return false
    }
    if (!"https".equals(uri.scheme, ignoreCase = true)) return false
    if (uri.rawUserInfo != null || uri.userInfo != null) return false
    val rawAuthority = uri.rawAuthority ?: return false
    if (rawAuthority.isEmpty() || rawAuthority.contains('@') || rawAuthority.contains('%')) return false
    if (rawAuthority.any { it <= ' ' || it == '\\' }) return false
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    if (host.isEmpty() || host.endsWith('.') || host.contains(':') || IPV4_LITERAL_REGEX.matches(host)) {
        return false
    }
    if (host !in allowedHosts) return false
    val port = uri.port
    if (port != -1 && port != 443) return false
    val expectedAuthority = if (port == 443) "$host:443" else host
    return rawAuthority.lowercase(Locale.ROOT) == expectedAuthority
}

/**
 * Verifies the raw/base64-encoded ECDSA P-256 (SHA256withECDSA) signature of `SHA256SUMS.txt`
 * against the pinned release signing public key ([RELEASE_SIGNING_PUBKEY_SPKI_B64]).
 */
fun verifyChecksumsSignature(
    sumsBytes: ByteArray,
    sigBytesRaw: ByteArray,
    pubkeySpkiB64: String = RELEASE_SIGNING_PUBKEY_SPKI_B64,
): Boolean {
    if (sumsBytes.isEmpty() || sigBytesRaw.isEmpty()) return false
    return runCatching {
        val spkiDer = Base64.getDecoder().decode(pubkeySpkiB64.trim())
        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiDer))
        // Accept raw DER signature or base64-encoded DER signature (with optional whitespace/newline).
        val derSig = if (sigBytesRaw[0] == 0x30.toByte()) {
            sigBytesRaw
        } else {
            val cleaned = String(sigBytesRaw, Charsets.US_ASCII).filterNot { it.isWhitespace() }
            Base64.getDecoder().decode(cleaned)
        }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(pubKey)
        verifier.update(sumsBytes)
        verifier.verify(derSig)
    }.getOrDefault(false)
}

/**
 * Validates signed `SHA256SUMS.txt` metadata headers required by Contract #6:
 * `# flippad-product: flippad`, `# flippad-version: <X.Y.Z>`, `# flippad-expires: <RFC3339 UTC>`.
 * Fails closed on missing/duplicate headers, wrong product, version mismatch, or expiry.
 */
fun validateSha256SumsMetadata(
    content: String,
    expectedVersion: String,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    var product: String? = null
    var version: String? = null
    var expiresMs: Long? = null
    var createdMs: Long? = null
    for (rawLine in content.lineSequence()) {
        val line = rawLine.trim()
        if (!line.startsWith('#')) continue
        val body = line.removePrefix("#").trim()
        val colon = body.indexOf(':')
        if (colon <= 0) continue
        val key = body.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = body.substring(colon + 1).trim()
        when (key) {
            "flippad-product" -> {
                if (product != null) return false
                product = value
            }
            "flippad-version" -> {
                if (version != null) return false
                version = value
            }
            "flippad-created" -> {
                if (createdMs != null) return false
                createdMs = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull() ?: return false
            }
            "flippad-expires" -> {
                if (expiresMs != null) return false
                expiresMs = runCatching { Instant.parse(value).toEpochMilli() }.getOrNull() ?: return false
            }
        }
    }
    if (product != EXPECTED_RELEASE_PRODUCT) return false
    val parsedHeaderVer = version?.let(::parseSemver) ?: return false
    val parsedExpectedVer = parseSemver(expectedVersion) ?: return false
    if (parsedHeaderVer != parsedExpectedVer) return false
    val exp = expiresMs ?: return false
    if (nowMs > exp) return false
    if (createdMs != null && createdMs > exp) return false
    return true
}

/** Validates that a release page link belongs strictly to the FlipPad GitHub repository over HTTPS. */
fun isSafeReleaseUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.contains('\\')) return false
    if (!trimmed.startsWith(RELEASE_PAGE_PREFIX) || !isAllowedUpdateUrl(trimmed)) return false
    val pathSegments = try {
        URI(trimmed).rawPath.orEmpty().split('/')
    } catch (_: Exception) {
        return false
    }
    return pathSegments.none { it == ".." || it == "." }
}

/** Evaluates whether an automatic background update check should run for [mode] and cooldown. */
fun shouldAutoCheck(mode: UpdateMode, lastCheckMs: Long, nowMs: Long): Boolean {
    val cooldownMs = when (mode) {
        UpdateMode.MANUAL -> return false
        UpdateMode.NOTIFY_ONLY -> NOTIFY_COOLDOWN_MS
        UpdateMode.AUTO_INSTALL -> AUTO_COOLDOWN_MS
    }
    return lastCheckMs <= 0L || (nowMs - lastCheckMs) >= cooldownMs
}

/**
 * Evaluates whether opening the app should trigger an automatic check for this launch session.
 * Never triggers in [UpdateMode.MANUAL], at most once per launch session, and never restarts
 * automatically if the user cancelled an update in this session.
 */
fun shouldRunCheckOnAppOpen(
    mode: UpdateMode,
    sessionChecked: Boolean,
    cancelledForSession: Boolean,
    lastCheckMs: Long,
    nowMs: Long,
): Boolean {
    if (mode == UpdateMode.MANUAL || sessionChecked) return false
    if (mode == UpdateMode.AUTO_INSTALL && cancelledForSession) return false
    return shouldAutoCheck(mode, lastCheckMs, nowMs)
}

/** Returns `true` when the "Update Available" modal popup should be displayed for [state]. */
fun shouldShowAvailablePopup(
    state: UpdateState,
    dismissedVersion: String?,
): Boolean {
    if (state !is UpdateState.Available) return false
    return dismissedVersion != state.release.version
}

/** Returns `true` when the active "Updating FlipPad…" / permission modal popup should be displayed. */
fun shouldShowUpdatingPopup(
    state: UpdateState,
    cancelledForSession: Boolean,
): Boolean = when (state) {
    is UpdateState.Downloading,
    is UpdateState.Verifying,
    is UpdateState.Countdown,
    -> !cancelledForSession

    is UpdateState.NeedsPermission -> !cancelledForSession
    else -> false
}

/** Resolves the state to return to after the user taps Cancel. */
fun resolveStateAfterCancel(current: UpdateState): UpdateState {
    val release = when (current) {
        is UpdateState.Available -> current.release
        is UpdateState.Downloading -> current.release
        is UpdateState.Verifying -> current.release
        is UpdateState.Countdown -> current.release
        is UpdateState.Ready -> current.release
        is UpdateState.NeedsPermission -> current.release
        is UpdateState.Error -> current.release
        UpdateState.Idle, UpdateState.Checking, is UpdateState.UpToDate -> null
    }
    return if (release != null) UpdateState.Available(release) else UpdateState.Idle
}

internal fun copyStreamWithHashAndCancel(
    input: InputStream,
    output: OutputStream,
    digest: MessageDigest,
    maxBytes: Long,
    cancelled: AtomicBoolean,
    onProgress: (Long) -> Unit = {},
): Long {
    val buf = ByteArray(BUFFER_BYTES)
    var totalRead = 0L
    while (true) {
        if (cancelled.get()) throw CancellationException("Update cancelled")
        val read = input.read(buf)
        if (read == -1) break
        if (cancelled.get()) throw CancellationException("Update cancelled")
        totalRead += read.toLong()
        if (totalRead > maxBytes) {
            throw SecurityException("APK exceeds maximum allowed size")
        }
        digest.update(buf, 0, read)
        output.write(buf, 0, read)
        onProgress(totalRead)
    }
    return totalRead
}

internal suspend fun runPreInstallCountdown(
    seconds: Int = PRE_INSTALL_COUNTDOWN_SECONDS,
    cancelled: AtomicBoolean,
    onTick: (Int) -> Unit,
    delayFn: suspend (Long) -> Unit = { delay(it) },
): Boolean {
    for (remaining in seconds downTo 1) {
        if (cancelled.get()) return false
        onTick(remaining)
        delayFn(1_000L)
        if (cancelled.get()) return false
    }
    return !cancelled.get()
}

/**
 * Selects exact `app-release.apk` and `SHA256SUMS.txt` assets from a GitHub Releases JSON object.
 * Rejects drafts, prereleases, non-semver tags, disallowed hosts, duplicates, and oversized APKs.
 */
fun selectReleaseAssets(releaseJson: JSONObject): ReleaseAssets? {
    if (releaseJson.optBoolean("draft", false) || releaseJson.optBoolean("prerelease", false)) {
        return null
    }
    val tagName = releaseJson.optString("tag_name", "").trim()
    val parsedVersion = parseSemver(tagName) ?: return null
    val assets = releaseJson.optJSONArray("assets") ?: return null

    var apkUrl: String? = null
    var apkSize = 0L
    var checksumsUrl: String? = null
    var checksumsSigUrl: String? = null

    for (i in 0 until assets.length()) {
        val item = assets.optJSONObject(i) ?: continue
        val name = item.optString("name", "")
        val url = item.optString("browser_download_url", "").trim()
        when (name) {
            APK_ASSET_NAME -> {
                if (apkUrl != null || !isAllowedUpdateUrl(url)) return null
                val size = item.optLong("size", 0L)
                if (size < 0L || size > MAX_APK_BYTES) return null
                apkUrl = url
                apkSize = size
            }

            CHECKSUMS_ASSET_NAME -> {
                if (checksumsUrl != null || !isAllowedUpdateUrl(url)) return null
                checksumsUrl = url
            }

            CHECKSUMS_SIG_ASSET_NAME -> {
                if (checksumsSigUrl != null || !isAllowedUpdateUrl(url)) return null
                checksumsSigUrl = url
            }
        }
    }

    val resolvedApk = apkUrl ?: return null
    val resolvedSums = checksumsUrl ?: return null
    val resolvedSig = checksumsSigUrl ?: return null
    val rawHtmlUrl = releaseJson.optString("html_url", "").trim()
    val safeHtmlUrl = if (isSafeReleaseUrl(rawHtmlUrl)) rawHtmlUrl else ""
    val notes = sanitizeReleaseNotes(releaseJson.optString("body", ""))

    return ReleaseAssets(
        version = parsedVersion.toString(),
        tagName = tagName,
        apkUrl = resolvedApk,
        apkSize = apkSize,
        checksumsUrl = resolvedSums,
        checksumsSigUrl = resolvedSig,
        releaseUrl = safeHtmlUrl,
        releaseNotes = notes,
    )
}

internal fun sanitizeReleaseNotes(raw: String): String {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
    return if (normalized.length <= MAX_RELEASE_NOTES_CHARS) {
        normalized
    } else {
        normalized.take(MAX_RELEASE_NOTES_CHARS - 1).trimEnd() + "…"
    }
}

internal fun hexToBytes(hex: String): ByteArray? {
    if (hex.length != 64) return null
    val out = ByteArray(32)
    for (i in 0 until 32) {
        val hi = Character.digit(hex[i * 2], 16)
        val lo = Character.digit(hex[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

/**
 * Zero-dependency Android APK self-updater backed by GitHub Releases HTTPS API, strict redirect
 * host allowlisting, constant-time SHA-256 verification, `PackageManager` archive validation,
 * and `FileProvider` install handoff.
 */
class UpdateManager(
    context: Context,
    private val prefs: FlipPadPrefs,
    private val isForeground: () -> Boolean,
    private val isActivelyConnected: () -> Boolean,
    private val onNotify: (String) -> Unit = {},
    private val onLog: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val updatesDir = File(appContext.cacheDir, UPDATES_SUBDIR)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)
    private val cancelledFlag = AtomicBoolean(false)
    private val runGeneration = AtomicLong(0L)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _cancelledForSessionFlow = MutableStateFlow(false)
    val cancelledForSessionFlow: StateFlow<Boolean> = _cancelledForSessionFlow.asStateFlow()

    @Volatile
    private var cancelledForSession: Boolean = false

    @Volatile
    private var sessionChecked: Boolean = false

    @Volatile
    private var awaitingInstallPermission: Boolean = false

    @Volatile
    private var activeConnection: HttpsURLConnection? = null

    @Volatile
    private var activeJob: Job? = null

    init {
        cleanupUpdatesDir()
    }

    fun onAppForeground(inForeground: Boolean) {
        if (!inForeground) return
        val current = _state.value
        if (awaitingInstallPermission && current is UpdateState.NeedsPermission) {
            if (canRequestPackageInstalls()) {
                awaitingInstallPermission = false
                val apkFile = File(current.apkPath)
                _state.value = UpdateState.Ready(current.release, current.apkPath, current.sha256)
                launchInstallerAsync(current.release, apkFile, current.sha256, userInitiated = true)
                return
            }
        }
        maybeCheckOnAppOpen()
    }

    fun maybeCheckOnAppOpen() {
        val settings = prefs.currentSettings()
        if (!shouldRunCheckOnAppOpen(
                mode = settings.updateMode,
                sessionChecked = sessionChecked,
                cancelledForSession = cancelledForSession,
                lastCheckMs = settings.lastUpdateCheckMs,
                nowMs = System.currentTimeMillis(),
            )
        ) {
            return
        }
        if (!hasNetworkConnection()) return
        sessionChecked = true
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        if (!busy.compareAndSet(false, true)) {
            if (manual) onNotify("Update check already running")
            return
        }
        val generation = runGeneration.incrementAndGet()
        if (manual) {
            cancelledFlag.set(false)
        }
        val previousRelease = currentReleaseOrNull(_state.value)
        activeJob = scope.launch {
            try {
                if (manual || _state.value !is UpdateState.Ready) {
                    _state.value = UpdateState.Checking
                }
                val now = System.currentTimeMillis()
                val jsonText = fetchText(
                    url = RELEASE_API_URL,
                    accept = "application/vnd.github+json",
                    maxBytes = MAX_API_BYTES,
                    allowApiHostOnFirstHop = true,
                )
                if (runGeneration.get() != generation || (!manual && cancelledFlag.get())) return@launch
                prefs.updateSettings { it.copy(lastUpdateCheckMs = now) }

                val release = selectReleaseAssets(JSONObject(jsonText))
                if (release == null) {
                    // Keep any previously verified Ready APK on transient/malformed API response.
                    if (_state.value !is UpdateState.Ready && _state.value !is UpdateState.NeedsPermission) {
                        _state.value = UpdateState.UpToDate(now)
                    }
                    if (manual) onNotify("No valid release found")
                    return@launch
                }
                if (!isNewer(release.tagName, BuildConfig.VERSION_NAME)) {
                    cleanupUpdatesDir()
                    _state.value = UpdateState.UpToDate(now)
                    if (manual) onNotify("FlipPad v${BuildConfig.VERSION_NAME} is up to date")
                    return@launch
                }

                // Preserve an already-verified APK for the exact same version.
                val existingFile = File(updatesDir, APK_ASSET_NAME)
                val cur = _state.value
                val sameVerified = (cur is UpdateState.Ready && cur.release.version == release.version) ||
                    (cur is UpdateState.NeedsPermission && cur.release.version == release.version)
                if (sameVerified && existingFile.isFile) {
                    return@launch
                }

                onLog("Found update v${release.version} (current v${BuildConfig.VERSION_NAME})")
                val mode = prefs.currentSettings().updateMode
                if (!manual && mode == UpdateMode.AUTO_INSTALL && !cancelledForSession) {
                    cancelledFlag.set(false)
                    _cancelledForSessionFlow.value = false
                    downloadVerifyAndMaybeInstall(release, userInitiated = false, generation = generation)
                } else {
                    _state.value = UpdateState.Available(release)
                    if (!manual && mode == UpdateMode.NOTIFY_ONLY) {
                        onNotify("Update v${release.version} available")
                    }
                }
            } catch (ce: CancellationException) {
                if (runGeneration.get() == generation) {
                    _state.value = resolveStateAfterCancel(_state.value)
                }
                throw ce
            } catch (t: Throwable) {
                if (runGeneration.get() != generation || cancelledFlag.get()) return@launch
                val msg = friendlyErrorMessage(t)
                onLog("Check failed: $msg")
                if (manual || previousRelease == null) {
                    _state.value = UpdateState.Error(msg, previousRelease)
                }
                if (manual) onNotify("Update check failed")
            } finally {
                if (runGeneration.get() == generation) {
                    activeJob = null
                    busy.set(false)
                }
            }
        }
    }

    fun downloadAndInstall() {
        val release = when (val s = _state.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Ready -> {
                cancelledFlag.set(false)
                cancelledForSession = false
                _cancelledForSessionFlow.value = false
                launchInstallerAsync(s.release, File(s.apkPath), s.sha256, userInitiated = true)
                return
            }

            is UpdateState.NeedsPermission -> {
                cancelledFlag.set(false)
                cancelledForSession = false
                _cancelledForSessionFlow.value = false
                installReadyOrRequestPermission()
                return
            }

            is UpdateState.Error -> s.release
            else -> null
        } ?: return

        if (!busy.compareAndSet(false, true)) return
        cancelledFlag.set(false)
        cancelledForSession = false
        _cancelledForSessionFlow.value = false
        val generation = runGeneration.incrementAndGet()
        activeJob = scope.launch {
            try {
                downloadVerifyAndMaybeInstall(release, userInitiated = true, generation = generation)
            } catch (ce: CancellationException) {
                if (runGeneration.get() == generation) {
                    cleanupUpdatesDir()
                    _state.value = UpdateState.Available(release)
                }
                throw ce
            } catch (t: Throwable) {
                if (runGeneration.get() != generation || cancelledFlag.get()) return@launch
                cleanupUpdatesDir()
                val msg = friendlyErrorMessage(t)
                onLog("Download failed: $msg")
                _state.value = UpdateState.Error(msg, release)
                onNotify("Update failed: $msg")
            } finally {
                if (runGeneration.get() == generation) {
                    activeJob = null
                    busy.set(false)
                }
            }
        }
    }

    /**
     * Immediately aborts any active download, verification, countdown, or pending permission flow,
     * deletes cached update files, suppresses auto-restarting for this session, and returns state
     * cleanly to `Available` (when metadata exists) or `Idle`.
     */
    fun cancelUpdate() {
        cancelledFlag.set(true)
        cancelledForSession = true
        _cancelledForSessionFlow.value = true
        awaitingInstallPermission = false
        val cancelGen = runGeneration.incrementAndGet()
        val nextState = resolveStateAfterCancel(_state.value)
        val connToClose = activeConnection
        activeConnection = null
        val jobToCancel = activeJob
        activeJob = null
        jobToCancel?.cancel()
        // Release busy immediately so user can retry without waiting on a stalled TLS/redirect socket.
        busy.set(false)
        _state.value = nextState
        onLog("Update cancelled")
        onNotify("Update cancelled")
        scope.launch {
            runCatching { connToClose?.disconnect() }
            runCatching { jobToCancel?.join() }
            if (runGeneration.get() == cancelGen) {
                cleanupUpdatesDir()
            }
        }
    }

    fun installReadyOrRequestPermission() {
        when (val s = _state.value) {
            is UpdateState.Ready -> launchInstallerAsync(s.release, File(s.apkPath), s.sha256, userInitiated = true)
            is UpdateState.NeedsPermission -> {
                if (canRequestPackageInstalls()) {
                    awaitingInstallPermission = false
                    _state.value = UpdateState.Ready(s.release, s.apkPath, s.sha256)
                    launchInstallerAsync(s.release, File(s.apkPath), s.sha256, userInitiated = true)
                } else {
                    openUnknownSourcesSettings()
                }
            }

            else -> Unit
        }
    }

    fun openUnknownSourcesSettings() {
        val current = _state.value
        if (current is UpdateState.NeedsPermission || current is UpdateState.Ready) {
            awaitingInstallPermission = true
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            appContext.startActivity(intent)
        }.onFailure { err ->
            awaitingInstallPermission = false
            onNotify("Open Settings > Install unknown apps manually")
            onLog("Failed to open unknown sources settings: ${err.message}")
        }
    }

    fun release() {
        cancelledFlag.set(true)
        val connToClose = activeConnection
        activeConnection = null
        activeJob?.cancel()
        activeJob = null
        scope.cancel()
        Thread {
            runCatching { connToClose?.disconnect() }
            cleanupPartFile()
        }.apply {
            isDaemon = true
            name = "FlipPad-UpdateRelease"
        }.start()
    }

    private suspend fun downloadVerifyAndMaybeInstall(
        release: ReleaseAssets,
        userInitiated: Boolean,
        generation: Long,
    ) {
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw IOException("Unable to create cache directory")
        }
        cleanupUpdatesDir()

        _state.value = UpdateState.Downloading(release, 0L, release.apkSize)
        val sumsBytes = fetchBytes(
            url = release.checksumsUrl,
            accept = "text/plain",
            maxBytes = MAX_CHECKSUMS_BYTES,
            allowApiHostOnFirstHop = false,
            generation = generation,
        )
        if (release.checksumsSigUrl.isBlank()) {
            throw SecurityException("Missing SHA256SUMS.txt.sig asset")
        }
        val sigBytes = fetchBytes(
            url = release.checksumsSigUrl,
            accept = "application/octet-stream",
            maxBytes = MAX_CHECKSUMS_SIG_BYTES,
            allowApiHostOnFirstHop = false,
            generation = generation,
        )
        if (!verifyChecksumsSignature(sumsBytes, sigBytes)) {
            throw SecurityException("SHA256SUMS.txt signature verification failed")
        }
        val sumsText = String(sumsBytes, Charsets.UTF_8)
        if (!validateSha256SumsMetadata(sumsText, release.version)) {
            throw SecurityException("SHA256SUMS.txt metadata/version/expiry invalid")
        }
        if (cancelledFlag.get() || runGeneration.get() != generation) {
            throw CancellationException("Update cancelled")
        }
        val expectedSha256 = parseSha256Sums(sumsText, APK_ASSET_NAME)
            ?: throw SecurityException("Missing SHA-256 entry for $APK_ASSET_NAME")
        val expectedBytes = hexToBytes(expectedSha256)
            ?: throw SecurityException("Invalid SHA-256 format")

        val partFile = File(updatesDir, PART_FILE_NAME)
        val finalFile = File(updatesDir, APK_ASSET_NAME)
        var success = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            downloadToFile(release, partFile, digest, generation)

            if (cancelledFlag.get() || runGeneration.get() != generation) {
                throw CancellationException("Update cancelled")
            }
            _state.value = UpdateState.Verifying(release)
            val actualBytes = digest.digest()
            if (!MessageDigest.isEqual(actualBytes, expectedBytes)) {
                throw SecurityException("SHA-256 checksum mismatch — download deleted")
            }

            verifyApkArchive(partFile, release)
            if (cancelledFlag.get() || runGeneration.get() != generation) {
                throw CancellationException("Update cancelled")
            }

            if (finalFile.exists() && !finalFile.delete()) {
                throw IOException("Could not replace previous cached APK")
            }
            if (!partFile.renameTo(finalFile)) {
                throw IOException("Could not finalize verified APK")
            }
            success = true
            onLog("Verified v${release.version} APK (sha256:${expectedSha256.take(12)}…)")

            if (!canRequestPackageInstalls()) {
                _state.value = UpdateState.NeedsPermission(release, finalFile.absolutePath, expectedSha256)
                if (userInitiated) {
                    openUnknownSourcesSettings()
                }
                return
            }

            if (!userInitiated) {
                val proceed = runPreInstallCountdown(
                    seconds = PRE_INSTALL_COUNTDOWN_SECONDS,
                    cancelled = cancelledFlag,
                    onTick = { remaining ->
                        if (runGeneration.get() == generation && !cancelledFlag.get()) {
                            _state.value = UpdateState.Countdown(
                                release = release,
                                apkPath = finalFile.absolutePath,
                                sha256 = expectedSha256,
                                secondsRemaining = remaining,
                            )
                        }
                    },
                )
                if (!proceed || runGeneration.get() != generation) {
                    success = false
                    throw CancellationException("Update cancelled")
                }
            }

            _state.value = UpdateState.Ready(release, finalFile.absolutePath, expectedSha256)
            if (userInitiated || (isForeground() && !isActivelyConnected())) {
                launchInstaller(release, finalFile, expectedSha256, userInitiated)
            } else {
                onNotify("Update v${release.version} verified & ready")
            }
        } finally {
            if (!success) {
                runCatching { partFile.delete() }
                runCatching { finalFile.delete() }
            }
        }
    }

    private suspend fun downloadToFile(
        release: ReleaseAssets,
        dest: File,
        digest: MessageDigest,
        generation: Long,
    ) {
        val conn = openValidatedHttpsConnection(
            initialUrl = release.apkUrl,
            accept = "application/octet-stream",
            allowApiHostOnFirstHop = false,
            generation = generation,
        )
        activeConnection = conn
        try {
            if (cancelledFlag.get() || runGeneration.get() != generation) {
                throw CancellationException("Update cancelled")
            }
            val contentLength = conn.contentLengthLong
            if (contentLength > MAX_APK_BYTES) {
                throw SecurityException("APK exceeds maximum allowed size")
            }
            val totalExpected = when {
                contentLength > 0L -> contentLength
                release.apkSize > 0L -> release.apkSize
                else -> 0L
            }
            var lastEmitMs = 0L
            var lastPercent = -1

            val totalRead = conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val written = copyStreamWithHashAndCancel(
                        input = input,
                        output = output,
                        digest = digest,
                        maxBytes = MAX_APK_BYTES,
                        cancelled = cancelledFlag,
                        onProgress = { bytesSoFar ->
                            val now = System.currentTimeMillis()
                            val pct = if (totalExpected > 0L) ((bytesSoFar * 100L) / totalExpected).toInt() else -1
                            if (now - lastEmitMs >= 100L || (pct != lastPercent && pct >= 0)) {
                                lastEmitMs = now
                                lastPercent = pct
                                if (runGeneration.get() == generation && !cancelledFlag.get()) {
                                    _state.value = UpdateState.Downloading(release, bytesSoFar, totalExpected)
                                }
                            }
                        },
                    )
                    output.fd.sync()
                    written
                }
            }
            coroutineContext.ensureActive()
            if (totalRead == 0L) throw IOException("Downloaded APK was empty")
            if (runGeneration.get() == generation && !cancelledFlag.get()) {
                _state.value = UpdateState.Downloading(release, totalRead, maxOf(totalExpected, totalRead))
            }
        } finally {
            if (activeConnection === conn) activeConnection = null
            conn.disconnect()
        }
    }

    private fun verifyApkArchive(apkFile: File, expectedRelease: ReleaseAssets? = null) {
        val canonicalDir = updatesDir.canonicalPath + File.separator
        val canonicalApk = apkFile.canonicalPath
        if (!canonicalApk.startsWith(canonicalDir)) {
            throw SecurityException("APK path escaped update cache")
        }
        if (expectedRelease != null && expectedRelease.apkSize > 0L && apkFile.length() != expectedRelease.apkSize) {
            throw SecurityException("APK size mismatch against release metadata")
        }
        val pm = appContext.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES.toLong()
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } ?: throw SecurityException("Downloaded file is not a valid Android APK")

        if (info.packageName != appContext.packageName) {
            throw SecurityException("APK package mismatch (${info.packageName})")
        }
        if (info.longVersionCode <= BuildConfig.VERSION_CODE.toLong()) {
            throw SecurityException("APK versionCode ${info.longVersionCode} is not newer than ${BuildConfig.VERSION_CODE}")
        }
        if (expectedRelease != null) {
            val apkVer = parseSemver(info.versionName.orEmpty())
            val targetVer = parseSemver(expectedRelease.version)
            if (apkVer == null || targetVer == null || apkVer != targetVer) {
                throw SecurityException("APK versionName (${info.versionName}) does not match release ${expectedRelease.version}")
            }
        }

        val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(flags))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val installedSigners = installedInfo.signingInfo?.apkContentsSigners.orEmpty()
            .map { sha256Hex(it.toByteArray()) }
            .toSet()
        val archiveSigners = info.signingInfo?.apkContentsSigners.orEmpty()
            .map { sha256Hex(it.toByteArray()) }
            .toSet()
        if (installedSigners.isEmpty() || archiveSigners.isEmpty() || installedSigners != archiveSigners) {
            throw SecurityException("APK signing certificate does not match installed FlipPad release key")
        }
    }

    private fun launchInstallerAsync(
        release: ReleaseAssets,
        apkFile: File,
        sha256: String,
        userInitiated: Boolean,
    ) {
        scope.launch {
            launchInstaller(release, apkFile, sha256, userInitiated)
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun launchInstaller(
        release: ReleaseAssets,
        apkFile: File,
        sha256: String,
        userInitiated: Boolean,
    ) {
        try {
            if (!apkFile.isFile) {
                _state.value = UpdateState.Available(release)
                onNotify("Cached update missing — tap Download & Install")
                return
            }
            verifyApkArchive(apkFile, release)

            if (!canRequestPackageInstalls()) {
                _state.value = UpdateState.NeedsPermission(release, apkFile.absolutePath, sha256)
                if (userInitiated && isForeground()) {
                    openUnknownSourcesSettings()
                }
                return
            }

            if (!isForeground()) {
                onNotify("Update v${release.version} verified — tap to install")
                return
            }

            awaitingInstallPermission = false
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                apkFile,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("FlipPad Update", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(installIntent)
        } catch (t: Throwable) {
            val msg = friendlyErrorMessage(t)
            onLog("Install launch failed: $msg")
            if (t is SecurityException) {
                cleanupUpdatesDir()
                _state.value = UpdateState.Error(msg, release)
            } else {
                onNotify("Could not open installer: $msg")
            }
        }
    }

    private fun fetchText(
        url: String,
        accept: String,
        maxBytes: Int,
        allowApiHostOnFirstHop: Boolean,
        generation: Long? = null,
    ): String = String(
        fetchBytes(url, accept, maxBytes, allowApiHostOnFirstHop, generation),
        Charsets.UTF_8,
    )

    private fun fetchBytes(
        url: String,
        accept: String,
        maxBytes: Int,
        allowApiHostOnFirstHop: Boolean,
        generation: Long? = null,
    ): ByteArray {
        val conn = openValidatedHttpsConnection(url, accept, allowApiHostOnFirstHop, generation)
        activeConnection = conn
        return try {
            val contentLength = conn.contentLengthLong
            if (contentLength > maxBytes.toLong()) {
                throw SecurityException("Response exceeds ${maxBytes / 1024} KiB limit")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            conn.inputStream.use { input ->
                while (true) {
                    if (cancelledFlag.get() || (generation != null && runGeneration.get() != generation)) {
                        throw CancellationException("Update cancelled")
                    }
                    val read = input.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        throw SecurityException("Response exceeds ${maxBytes / 1024} KiB limit")
                    }
                    out.write(buf, 0, read)
                }
            }
            out.toByteArray()
        } finally {
            if (activeConnection === conn) activeConnection = null
            conn.disconnect()
        }
    }

    private fun openValidatedHttpsConnection(
        initialUrl: String,
        accept: String,
        allowApiHostOnFirstHop: Boolean,
        generation: Long? = null,
    ): HttpsURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (cancelledFlag.get() || (generation != null && runGeneration.get() != generation)) {
                throw CancellationException("Update cancelled")
            }
            val urlAllowed = if (hop == 0 && allowApiHostOnFirstHop) {
                isAllowedApiUrl(currentUrl)
            } else {
                isAllowedUpdateUrl(currentUrl)
            }
            if (!urlAllowed) {
                throw SecurityException("Blocked disallowed update URL host")
            }
            val conn = (URL(currentUrl).openConnection() as? HttpsURLConnection)
                ?: throw SecurityException("HTTPS connection required")
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "FlipPad-Android/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("Accept", accept)
            if (hop == 0 && allowApiHostOnFirstHop) {
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            // Track connection BEFORE responseCode so cancelUpdate() can abort hung TLS/redirect handshakes.
            activeConnection = conn
            if (cancelledFlag.get() || (generation != null && runGeneration.get() != generation)) {
                if (activeConnection === conn) activeConnection = null
                conn.disconnect()
                throw CancellationException("Update cancelled")
            }

            val code = conn.responseCode
            when (code) {
                301, 302, 303, 307, 308 -> {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (activeConnection === conn) activeConnection = null
                    conn.disconnect()
                    if (location.isEmpty()) throw IOException("Redirect missing Location header")
                    if (hop >= MAX_REDIRECTS) throw IOException("Too many redirects")
                    currentUrl = try {
                        URI(currentUrl).resolve(location).toString()
                    } catch (_: Exception) {
                        throw SecurityException("Invalid redirect URI")
                    }
                }

                HttpsURLConnection.HTTP_OK -> return conn
                else -> {
                    if (activeConnection === conn) activeConnection = null
                    conn.disconnect()
                    throw IOException("HTTP $code")
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun canRequestPackageInstalls(): Boolean =
        runCatching { appContext.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    private fun hasNetworkConnection(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun cleanupUpdatesDir() {
        cleanupUpdatesDirIn(appContext.cacheDir)
    }

    private fun cleanupPartFile() {
        runCatching {
            File(updatesDir, PART_FILE_NAME).takeIf { it.exists() }?.delete()
        }
    }

    private fun currentReleaseOrNull(state: UpdateState): ReleaseAssets? = when (state) {
        is UpdateState.Available -> state.release
        is UpdateState.Downloading -> state.release
        is UpdateState.Verifying -> state.release
        is UpdateState.Countdown -> state.release
        is UpdateState.Ready -> state.release
        is UpdateState.NeedsPermission -> state.release
        is UpdateState.Error -> state.release
        UpdateState.Idle, UpdateState.Checking, is UpdateState.UpToDate -> null
    }

    private fun friendlyErrorMessage(t: Throwable): String = when (t) {
        is SecurityException -> t.message ?: "Update security check failed"
        is java.net.SocketTimeoutException -> "Connection timed out"
        is java.net.UnknownHostException -> "Offline or DNS unavailable"
        else -> t.message?.take(120)?.ifBlank { null } ?: t.javaClass.simpleName
    }

    companion object {
        /**
         * Deletes temporary downloaded APK/part files strictly inside `<cacheDir>/updates/`.
         * Safe to call from `Application.onCreate()` and `UpdateCleanupReceiver`.
         */
        fun cleanupCachedUpdates(context: Context) {
            cleanupUpdatesDirIn(context.applicationContext.cacheDir)
        }

        internal fun cleanupUpdatesDirIn(cacheDir: File) {
            runCatching {
                val updatesDir = File(cacheDir, UPDATES_SUBDIR)
                if (!updatesDir.exists()) return
                val canonicalRoot = cacheDir.canonicalPath + File.separator
                val canonicalTarget = updatesDir.canonicalPath
                if (!canonicalTarget.startsWith(canonicalRoot)) return
                updatesDir.listFiles()?.forEach { file ->
                    val canonicalChild = file.canonicalPath
                    if (!canonicalChild.startsWith(canonicalTarget + File.separator)) return@forEach
                    if (Files.isSymbolicLink(file.toPath())) {
                        file.delete()
                    } else if (file.isDirectory) {
                        file.deleteRecursively()
                    } else {
                        file.delete()
                    }
                }
            }
        }
    }
}
