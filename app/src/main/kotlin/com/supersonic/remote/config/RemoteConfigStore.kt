package com.supersonic.remote.config

import android.content.Context
import android.os.Environment
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

class RemoteConfigStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }
    private val prettyJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun load(): RemoteConfig {
        val raw = prefs.getString(KEY_CONFIG_JSON, null) ?: return RemoteConfig()
        return runCatching { json.decodeFromString<RemoteConfig>(raw) }.getOrDefault(RemoteConfig())
    }

    fun save(config: RemoteConfig) {
        prefs.edit().putString(KEY_CONFIG_JSON, json.encodeToString(config)).apply()
    }

    fun update(transform: (RemoteConfig) -> RemoteConfig): RemoteConfig {
        val next = transform(load())
        save(next)
        return next
    }

    fun importFromSdCard(): Result<Pair<RemoteConfig, String>> {
        val candidates = buildList {
            add(File("/sdcard/$CONFIG_FILENAME"))
            runCatching {
                @Suppress("DEPRECATION")
                add(File(Environment.getExternalStorageDirectory(), CONFIG_FILENAME))
            }
            runCatching {
                appContext.getExternalFilesDir(null)?.let { add(File(it, CONFIG_FILENAME)) }
            }
        }
        val existing = candidates.firstOrNull { file ->
            runCatching { file.exists() && file.canRead() && file.isFile }.getOrDefault(false)
        } ?: return Result.failure(
            IllegalStateException("No readable $CONFIG_FILENAME found on /sdcard or app external dir"),
        )

        return runCatching {
            val content = existing.readText(Charsets.UTF_8)
            val parsed = json.decodeFromString<RemoteConfig>(content)
            save(parsed)
            parsed to existing.absolutePath
        }
    }

    fun exportToSdCard(config: RemoteConfig = load()): Result<String> {
        val candidateDirs = buildList {
            add(File("/sdcard"))
            runCatching {
                @Suppress("DEPRECATION")
                add(Environment.getExternalStorageDirectory())
            }
            runCatching {
                appContext.getExternalFilesDir(null)?.let { add(it) }
            }
        }
        val targetDir = candidateDirs.firstOrNull { dir ->
            runCatching { (dir.exists() || dir.mkdirs()) && dir.isDirectory && dir.canWrite() }
                .getOrDefault(false)
        } ?: return Result.failure(
            IllegalStateException("No writable SD card directory found for $CONFIG_FILENAME"),
        )

        return runCatching {
            val encoded = prettyJson.encodeToString(config)
            val bytes = encoded.toByteArray(Charsets.UTF_8)
            val tmp = File(targetDir, "$CONFIG_FILENAME.tmp")
            val dest = File(targetDir, CONFIG_FILENAME)
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            // Verify tmp decodes cleanly before replacing the existing config.
            json.decodeFromString<RemoteConfig>(tmp.readText(Charsets.UTF_8))
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            check(dest.exists() && dest.length() > 0L) {
                "Backup file verification failed at ${dest.absolutePath}"
            }
            dest.absolutePath
        }
    }

    companion object {
        private const val PREFS_NAME = "supersonic_remote_prefs"
        private const val KEY_CONFIG_JSON = "remote_config_json"
        const val CONFIG_FILENAME = "remote_config.json"
    }
}
