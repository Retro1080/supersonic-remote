package com.supersonic.remote.ota

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import com.supersonic.remote.config.RemoteConfig
import com.supersonic.remote.config.RemoteConfigStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class InstalledVersions(
    val appVersionName: String,
    val appSemVer: SemVer?,
    val romVersion: RomVersion?,
    val romDisplay: String,
)

data class VerifiedDownload(
    val candidate: OtaReleaseCandidate,
    val file: File,
    val sha256: String,
    val backupPath: String? = null,
)

class OtaInstaller(
    private val context: Context,
    private val configStore: RemoteConfigStore,
    private val httpClient: OkHttpClient,
) {
    fun readInstalledVersions(): InstalledVersions {
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val appName = pkgInfo?.versionName ?: "0.0.0"
        val appSemVer = OtaVersionParser.parseSemVer(appName)

        val buildProps = readBuildProps()
        val explicitRomVer = buildProps["ro.supersonic.rom_version"]?.let {
            OtaVersionParser.parseRomVersion(it)
        }
        val dateFallbackRomVer = if (explicitRomVer == null) {
            buildProps["ro.build.date.utc"]?.toLongOrNull()?.let { utcSeconds ->
                val fmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                OtaVersionParser.parseRomVersion(fmt.format(Date(utcSeconds * 1000L)))
            }
        } else {
            null
        }
        val romVersion = explicitRomVer ?: dateFallbackRomVer
        val romDisplay = buildProps["ro.supersonic.rom_version"]
            ?.takeIf { it.isNotBlank() }
            ?: buildProps["ro.build.romversion"]?.takeIf { it.isNotBlank() }
            ?: buildProps["ro.build.display.id"]?.takeIf { it.isNotBlank() }
            ?: romVersion?.toString()
            ?: "Unknown"

        return InstalledVersions(
            appVersionName = appName,
            appSemVer = appSemVer,
            romVersion = romVersion,
            romDisplay = romDisplay,
        )
    }

    suspend fun downloadAndVerify(
        candidate: OtaReleaseCandidate,
        currentConfig: RemoteConfig,
        onStatus: (String) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<VerifiedDownload> {
        val expectedSha = resolveExpectedSha256(candidate).getOrElse { return Result.failure(it) }
        val downloadDir = resolveDownloadDir().getOrElse { return Result.failure(it) }

        val minRequired = if (candidate.kind == OtaKind.ROM) {
            maxOf(candidate.assetSizeBytes + 48L * MB, 150L * MB)
        } else {
            maxOf(candidate.assetSizeBytes + 32L * MB, 24L * MB)
        }
        val available = runCatching { StatFs(downloadDir.absolutePath).availableBytes }.getOrDefault(0L)
        if (available in 1 until minRequired) {
            val needMb = minRequired / MB
            val availMb = available / MB
            return Result.failure(
                IllegalStateException("Insufficient storage on ${downloadDir.absolutePath}: need ${needMb} MB, have ${availMb} MB"),
            )
        }

        val targetName = when (candidate.kind) {
            OtaKind.APP -> APP_UPDATE_FILENAME
            OtaKind.ROM -> try {
                OtaVersionParser.sanitizeZipFileName(candidate.assetName)
            } catch (e: IllegalArgumentException) {
                return Result.failure(e)
            }
        }
        val finalFile = File(downloadDir, targetName)
        val partFile = File(downloadDir, "$targetName.part")
        if (partFile.exists()) partFile.delete()

        onStatus("Downloading ${candidate.assetName}…")
        val req = Request.Builder()
            .url(candidate.assetUrl)
            .header("User-Agent", USER_AGENT)
            .build()

        val digest = MessageDigest.getInstance("SHA-256")
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("Download failed: HTTP ${resp.code()}"))
                }
                val body = resp.body()
                    ?: return Result.failure(IllegalStateException("Empty download response"))
                val totalBytes = if (body.contentLength() > 0L) body.contentLength() else candidate.assetSizeBytes

                var downloaded = 0L
                var lastReportMs = 0L
                val buf = ByteArray(32 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                onProgress(downloaded, totalBytes)
            }
        } catch (t: Throwable) {
            partFile.delete()
            return Result.failure(t)
        }

        onStatus("Verifying SHA-256 checksum…")
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
            partFile.delete()
            return Result.failure(
                IllegalStateException("SHA-256 mismatch (expected ${expectedSha.take(12)}…, got ${actualSha.take(12)}…)"),
            )
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            try {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            } catch (t: Throwable) {
                partFile.delete()
                finalFile.delete()
                return Result.failure(t)
            }
        }

        if (candidate.kind == OtaKind.APP) {
            onStatus("Verifying APK signature…")
            verifyApkArchiveMatchesInstalledSignature(finalFile).onFailure { err ->
                finalFile.delete()
                return Result.failure(err)
            }
        }

        val backupPath = if (candidate.kind == OtaKind.ROM) {
            onStatus("Backing up connection settings…")
            configStore.exportToSdCard(currentConfig).getOrElse { err ->
                return Result.failure(
                    IllegalStateException("Downloaded ROM verified, but config backup failed: ${err.message}", err),
                )
            }
        } else {
            null
        }

        return Result.success(
            VerifiedDownload(
                candidate = candidate,
                file = finalFile,
                sha256 = actualSha,
                backupPath = backupPath,
            ),
        )
    }

    fun installAppOtaAndSoftReboot(apkFile: File, currentConfig: RemoteConfig): Result<Unit> {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return Result.failure(IllegalStateException("APK file not found: ${apkFile.absolutePath}"))
        }
        // Best-effort backup before swapping the system launcher.
        configStore.exportToSdCard(currentConfig)

        val suPath = findSuBinary()
            ?: return Result.failure(IllegalStateException("No su binary found at /system/xbin/su or /system/bin/su"))

        val src = shellQuote(apkFile.absolutePath)
        val script = buildString {
            append("set -e\n")
            append("SRC=$src\n")
            append("DST='/system/priv-app/SupersonicRemote.apk'\n")
            append("TMP='/system/priv-app/SupersonicRemote.apk.new'\n")
            append("[ -s \"\$SRC\" ]\n")
            append("mount -o rw,remount /system\n")
            append("rm -f \"\$TMP\"\n")
            append("cp \"\$SRC\" \"\$TMP\"\n")
            append("chown 0:0 \"\$TMP\"\n")
            append("chmod 644 \"\$TMP\"\n")
            append("sync\n")
            append("mv \"\$TMP\" \"\$DST\"\n")
            append("rm -f /data/dalvik-cache/*SupersonicRemote* /cache/dalvik-cache/*SupersonicRemote*\n")
            append("rm -f /data/app/com.supersonic.remote-*.apk\n")
            append("rm -f \"\$SRC\"\n")
            append("sync\n")
            // Ignore EBUSY while the running SupersonicRemote process still holds an mmap FD.
            append("mount -o ro,remount /system 2>/dev/null || true\n")
            append("if [ -x /system/xbin/setsid ]; then\n")
            append("  /system/xbin/setsid /system/bin/sh -c 'sleep 1; setprop ctl.restart zygote; sleep 3; mount -o ro,remount /system >/dev/null 2>&1 || true' >/dev/null 2>&1 </dev/null &\n")
            append("else\n")
            append("  (sleep 1; setprop ctl.restart zygote; sleep 3; mount -o ro,remount /system >/dev/null 2>&1 || true) >/dev/null 2>&1 </dev/null &\n")
            append("fi\n")
        }

        val (exitCode, output) = runShellCommand(suPath, script)
        return if (exitCode == 0) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException("Root app update failed (exit $exitCode): ${output.ifBlank { "access denied" }}"),
            )
        }
    }

    fun launchPackageInstallerFallback(apkFile: File): Result<Unit> = runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    suspend fun installRomOtaInTwrp(zipFile: File, currentConfig: RemoteConfig): Result<String> {
        if (!zipFile.exists() || zipFile.length() <= 0L) {
            return Result.failure(IllegalStateException("ROM zip not found: ${zipFile.absolutePath}"))
        }
        // Hard requirement: dump current connection settings to remote_config.json before flashing.
        val backupPath = configStore.exportToSdCard(currentConfig).getOrElse { err ->
            return Result.failure(
                IllegalStateException("Failed to back up remote_config.json before ROM OTA: ${err.message}", err),
            )
        }

        val orsContent = try {
            OtaVersionParser.buildOpenRecoveryScript(zipFile.name)
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }

        val wroteDirect = writeOpenRecoveryScriptDirect(orsContent)
        if (!wroteDirect) {
            val suPath = findSuBinary()
                ?: return Result.failure(
                    IllegalStateException("Unable to write /cache/recovery/openrecoveryscript directly and no su binary found"),
                )
            val escaped = shellQuote(orsContent)
            val script = "mkdir -p /cache/recovery && printf '%s' $escaped > /cache/recovery/openrecoveryscript && chmod 644 /cache/recovery/openrecoveryscript && sync && test -s /cache/recovery/openrecoveryscript"
            val (code, output) = runShellCommand(suPath, script)
            if (code != 0) {
                return Result.failure(
                    IllegalStateException("Failed to write OpenRecoveryScript (exit $code): ${output.ifBlank { "denied" }}"),
                )
            }
        }

        // Verify script exists and is non-empty.
        val existsDirect = runCatching {
            val f = File(ORS_PATH)
            f.exists() && f.length() > 0L
        }.getOrDefault(false)
        if (!existsDirect) {
            val suPath = findSuBinary()
            if (suPath == null || runShellCommand(suPath, "test -s $ORS_PATH").first != 0) {
                return Result.failure(IllegalStateException("OpenRecoveryScript verification failed at $ORS_PATH"))
            }
        }

        val rebootedDirect = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.reboot("recovery")
            true
        }.getOrDefault(false)

        if (rebootedDirect) {
            delay(2_000L)
        }

        // Fallback via su if PowerManager.reboot did not take effect.
        val suPath = findSuBinary()
        if (suPath != null) {
            val (code, output) = runShellCommand(suPath, "sync && /system/bin/reboot recovery")
            if (code != 0) {
                return Result.failure(
                    IllegalStateException("Failed to reboot into recovery (exit $code): $output"),
                )
            }
        } else if (!rebootedDirect) {
            return Result.failure(
                IllegalStateException("Config backed up to $backupPath and recovery script staged, but reboot failed"),
            )
        }

        return Result.success(backupPath)
    }

    private fun writeOpenRecoveryScriptDirect(content: String): Boolean = runCatching {
        val dir = File("/cache/recovery")
        if (!dir.exists() && !dir.mkdirs()) return false
        val file = File(dir, "openrecoveryscript")
        FileOutputStream(file).use { out ->
            out.write(content.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        file.setReadable(true, false)
        val readback = file.readText(Charsets.UTF_8)
        readback == content
    }.getOrDefault(false)

    private fun resolveExpectedSha256(candidate: OtaReleaseCandidate): Result<String> {
        val shaUrl = candidate.sha256AssetUrl
        if (!shaUrl.isNullOrBlank()) {
            val res = runCatching {
                val req = Request.Builder()
                    .url(shaUrl)
                    .header("User-Agent", USER_AGENT)
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("Checksum download failed: HTTP ${resp.code()}")
                    }
                    val text = resp.body()?.string().orEmpty()
                    OtaVersionParser.parseSha256(text)
                        ?: error("Invalid SHA-256 format in ${candidate.assetName}.sha256")
                }
            }
            if (res.isSuccess) return res
            if (candidate.inlineSha256.isNullOrBlank()) return res
        }
        val inline = candidate.inlineSha256
        return if (!inline.isNullOrBlank()) {
            Result.success(inline)
        } else {
            Result.failure(IllegalStateException("Release is missing SHA-256 checksum"))
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkArchiveMatchesInstalledSignature(apkFile: File): Result<Unit> = runCatching {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
            ?: error("Downloaded APK could not be parsed")
        if (archive.packageName != context.packageName) {
            error("APK package mismatch: expected ${context.packageName}, got ${archive.packageName}")
        }
        val archiveSigs = archive.signatures
        if (archiveSigs.isNullOrEmpty()) {
            error("Downloaded APK has no signature")
        }
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val installedSigs = installed.signatures
        if (installedSigs.isNullOrEmpty() || archiveSigs.toSet() != installedSigs.toSet()) {
            error("APK signature mismatch — refusing to overwrite system launcher")
        }
    }

    private fun resolveDownloadDir(): Result<File> {
        val candidates = buildList {
            add(File("/sdcard/Download"))
            runCatching {
                @Suppress("DEPRECATION")
                add(File(Environment.getExternalStorageDirectory(), "Download"))
            }
        }
        val dir = candidates.firstOrNull { candidate ->
            runCatching { (candidate.exists() || candidate.mkdirs()) && candidate.isDirectory && candidate.canWrite() }
                .getOrDefault(false)
        } ?: return Result.failure(IllegalStateException("No writable /sdcard/Download directory found"))
        return Result.success(dir)
    }

    private fun readBuildProps(): Map<String, String> = runCatching {
        val file = File("/system/build.prop")
        if (!file.exists() || !file.canRead()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        FileInputStream(file).bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                val idx = trimmed.indexOf('=')
                if (idx <= 0) continue
                map[trimmed.substring(0, idx).trim()] = trimmed.substring(idx + 1).trim()
            }
        }
        map
    }.getOrDefault(emptyMap())

    private fun findSuBinary(): String? {
        for (path in listOf("/system/xbin/su", "/system/bin/su")) {
            val f = File(path)
            if (f.exists() && f.canExecute()) return path
        }
        return null
    }

    private fun runShellCommand(suPath: String, script: String): Pair<Int, String> {
        return try {
            val proc = ProcessBuilder(suPath, "-c", script)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
            val code = proc.waitFor()
            code to out
        } catch (t: Throwable) {
            -1 to (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    companion object {
        private const val MB = 1024L * 1024L
        private const val USER_AGENT = "SupersonicRemote-OTA"
        private const val APP_UPDATE_FILENAME = "SupersonicRemote-update.apk"
        private const val ORS_PATH = "/cache/recovery/openrecoveryscript"
    }
}
