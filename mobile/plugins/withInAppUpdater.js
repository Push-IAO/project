const fs = require('node:fs')
const path = require('node:path')
const {
  withAndroidManifest,
  withAppBuildGradle,
  withDangerousMod,
  withMainApplication,
} = require('@expo/config-plugins')

const FILE_PATHS_XML = `<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <external-files-path name="external_files" path="." />
    <files-path name="internal_files" path="." />
    <cache-path name="cache_files" path="." />
</paths>
`

const UPDATER_MODULE_KT = `package com.tomato.dispatch.updater

import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class TomatoUpdaterModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)

    override fun getName(): String = "TomatoUpdater"

    private fun emitProgress(percent: Int, bytesDownloaded: Long, totalBytes: Long) {
        val params = Arguments.createMap().apply {
            putInt("progressPercent", percent)
            putDouble("bytesDownloaded", bytesDownloaded.toDouble())
            putDouble("totalBytes", totalBytes.toDouble())
        }
        if (reactContext.hasActiveReactInstance()) {
            reactContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("TomatoUpdateProgress", params)
        }
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required for React Native NativeEventEmitter compatibility.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required for React Native NativeEventEmitter compatibility.
    }

    @ReactMethod
    fun cancelDownload() {
        cancelled.set(true)
    }

    @ReactMethod
    fun canInstallApk(promise: Promise) {
        try {
            val allowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                reactContext.packageManager.canRequestPackageInstalls()
            } else {
                true
            }
            promise.resolve(allowed)
        } catch (e: Exception) {
            promise.resolve(false)
        }
    }

    @ReactMethod
    fun requestInstallPermission(promise: Promise) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:\${reactContext.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                reactContext.startActivity(intent)
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("PERMISSION_ERROR", e.message, e)
        }
    }

    private fun openFollowingRedirects(startUrl: String, maxRedirects: Int = 8): HttpURLConnection {
        var currentUrl = startUrl
        var redirects = 0
        while (true) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 25_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "TomatoDispatch-AndroidApp")
                setRequestProperty("Accept", "application/octet-stream,application/vnd.android.package-archive,*/*")
            }
            val code = connection.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank() || redirects >= maxRedirects) {
                    throw IllegalStateException("Too many redirects while downloading APK")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
                continue
            }
            return connection
        }
    }

    @ReactMethod
    fun downloadApk(downloadUrl: String, fileName: String, promise: Promise) {
        cancelled.set(false)
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                val baseDir = reactContext.getExternalFilesDir(null) ?: reactContext.filesDir
                val updatesDir = File(baseDir, "updates").apply {
                    if (!exists()) mkdirs()
                }
                val safeName = if (fileName.endsWith(".apk")) fileName else "TomatoDispatch-android.apk"
                val targetFile = File(updatesDir, safeName)
                if (targetFile.exists()) {
                    targetFile.delete()
                }

                connection = openFollowingRedirects(downloadUrl)
                val code = connection.responseCode
                if (code !in 200..299) {
                    promise.reject("HTTP_ERROR", "Download failed with HTTP \$code")
                    return@execute
                }

                val totalBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    connection.contentLengthLong
                } else {
                    connection.contentLength.toLong()
                }

                var bytesCopied = 0L
                var lastPercent = -1
                var lastUnknownEmitBytes = 0L

                connection.inputStream.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            if (cancelled.get()) {
                                output.close()
                                targetFile.delete()
                                promise.reject("CANCELLED", "Download cancelled")
                                return@execute
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesCopied += read

                            if (totalBytes > 0) {
                                val pct = ((bytesCopied * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    emitProgress(pct, bytesCopied, totalBytes)
                                }
                            } else if (bytesCopied - lastUnknownEmitBytes >= 256 * 1024) {
                                lastUnknownEmitBytes = bytesCopied
                                emitProgress(-1, bytesCopied, -1L)
                            }
                        }
                        output.flush()
                    }
                }

                emitProgress(100, bytesCopied, if (totalBytes > 0) totalBytes else bytesCopied)
                promise.resolve(targetFile.absolutePath)
            } catch (e: Exception) {
                promise.reject("DOWNLOAD_FAILED", e.message ?: "Failed to download APK", e)
            } finally {
                connection?.disconnect()
            }
        }
    }

    @ReactMethod
    fun validateApk(apkPath: String, promise: Promise) {
        try {
            val file = File(apkPath)
            if (!file.exists()) {
                val res = Arguments.createMap().apply {
                    putBoolean("isValid", false)
                    putBoolean("hasSignatureConflict", false)
                    putString("reason", "Downloaded APK file not found.")
                }
                promise.resolve(res)
                return
            }

            val pm = reactContext.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES or @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }

            val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(file.absolutePath, flags)
            }

            if (archiveInfo == null) {
                val res = Arguments.createMap().apply {
                    putBoolean("isValid", false)
                    putBoolean("hasSignatureConflict", false)
                    putString("reason", "Could not parse downloaded APK package.")
                }
                promise.resolve(res)
                return
            }

            val downloadedPackage = archiveInfo.packageName
            if (!downloadedPackage.isNullOrEmpty() && downloadedPackage != reactContext.packageName) {
                val res = Arguments.createMap().apply {
                    putBoolean("isValid", false)
                    putBoolean("hasSignatureConflict", true)
                    putString(
                        "reason",
                        "Package mismatch: downloaded '\$downloadedPackage' while installed app is '\${reactContext.packageName}'."
                    )
                }
                promise.resolve(res)
                return
            }

            val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(reactContext.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(reactContext.packageName, flags)
            }

            val installedSigs = extractSignatures(installedInfo)
            val downloadedSigs = extractSignatures(archiveInfo)

            if (installedSigs.isNotEmpty() && downloadedSigs.isNotEmpty()) {
                val matches = installedSigs.any { it in downloadedSigs }
                if (!matches) {
                    val res = Arguments.createMap().apply {
                        putBoolean("isValid", false)
                        putBoolean("hasSignatureConflict", true)
                        putString(
                            "reason",
                            "The downloaded release APK is signed with a different key than your currently installed build."
                        )
                    }
                    promise.resolve(res)
                    return
                }
            }

            val res = Arguments.createMap().apply {
                putBoolean("isValid", true)
                putBoolean("hasSignatureConflict", false)
                putString("packageName", downloadedPackage)
            }
            promise.resolve(res)
        } catch (e: Exception) {
            val res = Arguments.createMap().apply {
                putBoolean("isValid", true)
                putBoolean("hasSignatureConflict", false)
            }
            promise.resolve(res)
        }
    }

    private fun extractSignatures(info: PackageInfo): List<String> {
        val result = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                val certs = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
                certs?.forEach { result.add(it.toCharsString()) }
                signingInfo.apkContentsSigners?.forEach { sig ->
                    val s = sig.toCharsString()
                    if (!result.contains(s)) result.add(s)
                }
            }
        }
        @Suppress("DEPRECATION")
        info.signatures?.forEach { sig ->
            val s = sig.toCharsString()
            if (!result.contains(s)) result.add(s)
        }
        return result
    }

    @ReactMethod
    fun launchInstaller(apkPath: String, promise: Promise) {
        try {
            val apkFile = File(apkPath)
            val contentUri = FileProvider.getUriForFile(
                reactContext,
                "\${reactContext.packageName}.provider",
                apkFile
            )

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

            val targets = reactContext.packageManager.queryIntentActivities(installIntent, 0)
            for (res in targets) {
                val pkg = res.activityInfo?.packageName
                if (!pkg.isNullOrEmpty()) {
                    reactContext.grantUriPermission(pkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            reactContext.startActivity(installIntent)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("INSTALL_ERROR", e.message ?: "Failed to launch Android package installer", e)
        }
    }

    @ReactMethod
    fun copyToDownloads(apkPath: String, fileName: String, promise: Promise) {
        try {
            val apkFile = File(apkPath)
            val targetName = if (fileName.endsWith(".apk")) fileName else "TomatoDispatch-android.apk"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, targetName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = reactContext.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    reactContext.contentResolver.openOutputStream(uri)?.use { out ->
                        apkFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    promise.resolve(true)
                    return
                }
                promise.resolve(false)
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                apkFile.copyTo(File(dir, targetName), overwrite = true)
                promise.resolve(true)
            }
        } catch (e: Exception) {
            promise.reject("COPY_FAILED", e.message ?: "Failed to save APK to Downloads", e)
        }
    }
}
`

const UPDATER_PACKAGE_KT = `package com.tomato.dispatch.updater

import com.facebook.react.ReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.ViewManager

class TomatoUpdaterPackage : ReactPackage {
    override fun createNativeModules(reactContext: ReactApplicationContext): List<NativeModule> =
        listOf(TomatoUpdaterModule(reactContext))

    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> =
        emptyList()
}
`

function ensurePermission(manifest, permissionName) {
  manifest['uses-permission'] = manifest['uses-permission'] || []
  const exists = manifest['uses-permission'].some(
    (entry) => entry.$ && entry.$['android:name'] === permissionName,
  )
  if (!exists) {
    manifest['uses-permission'].push({ $: { 'android:name': permissionName } })
  }
}

function withInAppUpdater(config) {
  // 1. AndroidManifest: REQUEST_INSTALL_PACKAGES, POST_NOTIFICATIONS, FileProvider
  config = withAndroidManifest(config, (cfg) => {
    const manifest = cfg.modResults.manifest
    ensurePermission(manifest, 'android.permission.REQUEST_INSTALL_PACKAGES')
    ensurePermission(manifest, 'android.permission.POST_NOTIFICATIONS')

    const app = manifest.application && manifest.application[0]
    if (app) {
      app.provider = app.provider || []
      const hasProvider = app.provider.some(
        (p) => p.$ && p.$['android:authorities'] === '${applicationId}.provider',
      )
      if (!hasProvider) {
        app.provider.push({
          $: {
            'android:name': 'androidx.core.content.FileProvider',
            'android:authorities': '${applicationId}.provider',
            'android:exported': 'false',
            'android:grantUriPermissions': 'true',
          },
          'meta-data': [
            {
              $: {
                'android:name': 'android.support.FILE_PROVIDER_PATHS',
                'android:resource': '@xml/file_paths',
              },
            },
          ],
        })
      }
    }
    return cfg
  })

  // 2. Write file_paths.xml + Kotlin native updater module files
  config = withDangerousMod(config, [
    'android',
    (cfg) => {
      const resXmlDir = path.join(cfg.modRequest.platformProjectRoot, 'app', 'src', 'main', 'res', 'xml')
      fs.mkdirSync(resXmlDir, { recursive: true })
      fs.writeFileSync(path.join(resXmlDir, 'file_paths.xml'), FILE_PATHS_XML, 'utf8')

      const pkgDir = path.join(
        cfg.modRequest.platformProjectRoot,
        'app',
        'src',
        'main',
        'java',
        'com',
        'tomato',
        'dispatch',
        'updater',
      )
      fs.mkdirSync(pkgDir, { recursive: true })
      fs.writeFileSync(path.join(pkgDir, 'TomatoUpdaterModule.kt'), UPDATER_MODULE_KT, 'utf8')
      fs.writeFileSync(path.join(pkgDir, 'TomatoUpdaterPackage.kt'), UPDATER_PACKAGE_KT, 'utf8')
      return cfg
    },
  ])

  // 3. Register TomatoUpdaterPackage in MainApplication.kt
  config = withMainApplication(config, (cfg) => {
    let contents = cfg.modResults.contents
    const importLine = 'import com.tomato.dispatch.updater.TomatoUpdaterPackage'
    if (!contents.includes(importLine)) {
      contents = contents.replace(
        /^(package\s+[^\r\n]+[\r\n]+)/,
        `$1${importLine}\n`,
      )
    }
    if (!contents.includes('TomatoUpdaterPackage()')) {
      const applyRegex = /PackageList\(this\)\.packages\.apply\s*\{/
      if (applyRegex.test(contents)) {
        contents = contents.replace(
          applyRegex,
          'PackageList(this).packages.apply {\n          add(TomatoUpdaterPackage())',
        )
      } else {
        const listRegex = /val\s+packages\s*:\s*MutableList<ReactPackage>\s*=\s*PackageList\(this\)\.packages/
        if (listRegex.test(contents)) {
          contents = contents.replace(
            listRegex,
            '$&\n        packages.add(TomatoUpdaterPackage())',
          )
        }
      }
    }
    cfg.modResults.contents = contents
    return cfg
  })

  // 4. Optional CI release keystore wiring (falls back to deterministic debug signing for in-place updates)
  config = withAppBuildGradle(config, (cfg) => {
    let contents = cfg.modResults.contents
    if (!contents.includes('TOMATO_RELEASE_SIGNING')) {
      const releaseSigningBlock = `
        // TOMATO_RELEASE_SIGNING
        release {
            def ksPath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (ksPath != null && new File(ksPath).exists()) {
                storeFile file(ksPath)
                storePassword System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias System.getenv("ANDROID_KEY_ALIAS")
                keyPassword System.getenv("ANDROID_KEY_PASSWORD")
            } else {
                storeFile signingConfigs.debug.storeFile
                storePassword signingConfigs.debug.storePassword
                keyAlias signingConfigs.debug.keyAlias
                keyPassword signingConfigs.debug.keyPassword
            }
        }`
      contents = contents.replace(
        /(signingConfigs\s*\{[\s\S]*?debug\s*\{[\s\S]*?\})/,
        `$1\n${releaseSigningBlock}`,
      )
      contents = contents.replace(
        /(buildTypes\s*\{[\s\S]*?release\s*\{[\s\S]*?)signingConfig\s+signingConfigs\.debug/,
        '$1signingConfig signingConfigs.release',
      )
    }
    cfg.modResults.contents = contents
    return cfg
  })

  return config
}

module.exports = withInAppUpdater
