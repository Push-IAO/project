import Constants from 'expo-constants'
import * as Notifications from 'expo-notifications'
import AsyncStorage from '@react-native-async-storage/async-storage'
import { NativeEventEmitter, NativeModules, Platform } from 'react-native'
import { isVersionNewer, normalizeSemver } from './format'
import type { AppReleaseInfo } from './types'

const REPO_SLUG =
  (Constants.expoConfig?.extra as { githubRepo?: string } | undefined)?.githubRepo ||
  'Push-IAO/project'

const LATEST_RELEASE_API = `https://api.github.com/repos/${REPO_SLUG}/releases/latest`
const FALLBACK_APK_URL = `https://github.com/${REPO_SLUG}/releases/latest/download/TomatoDispatch-android.apk`
const RELEASES_PAGE_URL = `https://github.com/${REPO_SLUG}/releases`
const SNOOZE_KEY = 'tomato.dispatch.update.snoozed_tag'
const NOTIFIED_KEY = 'tomato.dispatch.update.notified_tag'
const UPDATE_CHANNEL_ID = 'app-updates'

export interface UpdateProgressPayload {
  progressPercent: number
  bytesDownloaded: number
  totalBytes: number
}

export interface ApkValidationResult {
  isValid: boolean
  hasSignatureConflict: boolean
  packageName?: string
  reason?: string
}

interface TomatoUpdaterNative {
  canInstallApk(): Promise<boolean>
  requestInstallPermission(): Promise<boolean>
  downloadApk(downloadUrl: string, fileName: string): Promise<string>
  cancelDownload(): void
  validateApk(apkPath: string): Promise<ApkValidationResult>
  launchInstaller(apkPath: string): Promise<boolean>
  copyToDownloads(apkPath: string, fileName: string): Promise<boolean>
}

const nativeUpdater: TomatoUpdaterNative | undefined =
  Platform.OS === 'android'
    ? (NativeModules.TomatoUpdater as TomatoUpdaterNative | undefined)
    : undefined

export function isNativeUpdaterAvailable(): boolean {
  return Platform.OS === 'android' && nativeUpdater != null
}

export function getInstalledVersion(): string {
  return normalizeSemver(Constants.expoConfig?.version ?? '1.0.0')
}

export function subscribeUpdateProgress(
  listener: (progress: UpdateProgressPayload) => void,
): () => void {
  if (!nativeUpdater) return () => undefined
  const emitter = new NativeEventEmitter(nativeUpdater as never)
  const sub = emitter.addListener('TomatoUpdateProgress', (event: unknown) => {
    listener(event as UpdateProgressPayload)
  })
  return () => sub.remove()
}

export async function configureUpdateNotifications(): Promise<void> {
  try {
    Notifications.setNotificationHandler({
      handleNotification: async () => ({
        shouldPlaySound: true,
        shouldSetBadge: true,
        shouldShowBanner: true,
        shouldShowList: true,
      }),
    })

    if (Platform.OS === 'android') {
      await Notifications.setNotificationChannelAsync(UPDATE_CHANNEL_ID, {
        name: 'App Updates',
        description: 'Alerts when a newer Tomato Dispatch APK is published on GitHub Releases.',
        importance: Notifications.AndroidImportance.HIGH,
        vibrationPattern: [0, 200, 120, 200],
        lightColor: '#e04a32',
      })
    }

    const perms = await Notifications.getPermissionsAsync()
    if (perms.status !== 'granted') {
      await Notifications.requestPermissionsAsync()
    }
  } catch {
    // Non-fatal in Expo Go / simulator environments without notification permission.
  }
}

export async function notifyUpdateAvailable(release: AppReleaseInfo): Promise<void> {
  if (Platform.OS !== 'android') return
  try {
    const lastNotified = await AsyncStorage.getItem(NOTIFIED_KEY)
    if (lastNotified === release.tagName) return

    await Notifications.scheduleNotificationAsync({
      content: {
        title: `Update Available: ${release.tagName}`,
        body: 'Tap to open Tomato Dispatch and download the new APK in-app.',
        data: { type: 'app_update', tag: release.tagName },
        color: '#e04a32',
      },
      trigger:
        Platform.OS === 'android'
          ? { channelId: UPDATE_CHANNEL_ID }
          : null,
    })

    await AsyncStorage.setItem(NOTIFIED_KEY, release.tagName)
  } catch {
    // Keep popup flow working even if notifications are denied.
  }
}

export async function checkLatestRelease(options?: {
  ignoreSnooze?: boolean
}): Promise<AppReleaseInfo | null> {
  const res = await fetch(LATEST_RELEASE_API, {
    headers: {
      Accept: 'application/vnd.github.v3+json',
      'User-Agent': 'TomatoDispatch-MobileApp',
    },
  })

  if (res.status === 404) return null
  if (!res.ok) throw new Error(`GitHub Releases returned HTTP ${res.status}`)

  const json = (await res.json()) as {
    tag_name?: string
    name?: string
    body?: string
    published_at?: string
    html_url?: string
    assets?: Array<{ name?: string; browser_download_url?: string; size?: number }>
  }

  const tagNameRaw = (json.tag_name ?? '').trim()
  if (!tagNameRaw) return null

  const normalizedTag = normalizeSemver(tagNameRaw)
  const currentVersion = getInstalledVersion()
  const isNewer = isVersionNewer(normalizedTag, currentVersion)

  if (!options?.ignoreSnooze && isNewer) {
    const snoozed = await AsyncStorage.getItem(SNOOZE_KEY)
    if (snoozed === `v${normalizedTag}`) {
      return null
    }
  }

  const apkAsset = (json.assets ?? []).find((a) => a.name?.toLowerCase().endsWith('.apk'))

  return {
    tagName: `v${normalizedTag}`,
    versionName: normalizedTag,
    releaseTitle: (json.name ?? '').trim() || `Tomato Dispatch v${normalizedTag}`,
    releaseNotes: (json.body ?? '').trim(),
    publishedAt: json.published_at ?? '',
    apkDownloadUrl: apkAsset?.browser_download_url || FALLBACK_APK_URL,
    apkSizeBytes: typeof apkAsset?.size === 'number' ? apkAsset.size : null,
    releasePageUrl: json.html_url || RELEASES_PAGE_URL,
    isNewer,
  }
}

export async function snoozeReleaseTag(tagName: string): Promise<void> {
  await AsyncStorage.setItem(SNOOZE_KEY, tagName)
}

export async function canInstallApk(): Promise<boolean> {
  if (!nativeUpdater) return false
  return nativeUpdater.canInstallApk()
}

export async function requestInstallPermission(): Promise<boolean> {
  if (!nativeUpdater) return false
  return nativeUpdater.requestInstallPermission()
}

export async function downloadUpdateApk(url: string): Promise<string> {
  if (!nativeUpdater) {
    throw new Error('In-app APK installation is available on installed Android builds.')
  }
  return nativeUpdater.downloadApk(url, 'TomatoDispatch-android.apk')
}

export function cancelUpdateDownload(): void {
  nativeUpdater?.cancelDownload()
}

export async function validateDownloadedApk(apkPath: string): Promise<ApkValidationResult> {
  if (!nativeUpdater) {
    return { isValid: false, hasSignatureConflict: false, reason: 'Android native updater unavailable.' }
  }
  return nativeUpdater.validateApk(apkPath)
}

export async function launchApkInstaller(apkPath: string): Promise<boolean> {
  if (!nativeUpdater) return false
  return nativeUpdater.launchInstaller(apkPath)
}

export async function copyApkToPublicDownloads(apkPath: string): Promise<boolean> {
  if (!nativeUpdater) return false
  return nativeUpdater.copyToDownloads(apkPath, 'TomatoDispatch-android.apk')
}
