import React, { useEffect, useState } from 'react'
import {
  Linking,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  Text,
  ToastAndroid,
  View,
} from 'react-native'
import { formatMegabytes } from '../lib/format'
import type { AppReleaseInfo } from '../lib/types'
import {
  canInstallApk,
  cancelUpdateDownload,
  copyApkToPublicDownloads,
  downloadUpdateApk,
  getInstalledVersion,
  isNativeUpdaterAvailable,
  launchApkInstaller,
  requestInstallPermission,
  subscribeUpdateProgress,
  validateDownloadedApk,
} from '../lib/updater'
import { IconArrowRight, IconDownload } from './Icons'

type DownloadState =
  | { kind: 'idle' }
  | { kind: 'downloading'; percent: number; bytes: number; total: number }
  | { kind: 'ready'; apkPath: string }
  | { kind: 'needsPermission'; apkPath: string }
  | { kind: 'signatureConflict'; apkPath: string; message: string; saved: boolean }
  | { kind: 'failed'; message: string }

interface UpdateModalProps {
  visible: boolean
  release: AppReleaseInfo | null
  onLater: () => void
  onDismiss: () => void
}

export function UpdateModal({ visible, release, onLater, onDismiss }: UpdateModalProps) {
  const [state, setState] = useState<DownloadState>({ kind: 'idle' })
  const currentVersion = getInstalledVersion()

  useEffect(() => {
    setState({ kind: 'idle' })
  }, [release?.tagName, visible])

  useEffect(() => {
    if (!visible) return
    return subscribeUpdateProgress((p) => {
      setState({
        kind: 'downloading',
        percent: p.progressPercent,
        bytes: p.bytesDownloaded,
        total: p.totalBytes,
      })
    })
  }, [visible])

  if (!release) return null

  async function startDownload() {
    if (!release) return

    // On iOS or Expo Go without native updater module, open GitHub Releases cleanly.
    if (!isNativeUpdaterAvailable()) {
      await Linking.openURL(
        Platform.OS === 'android' ? release.apkDownloadUrl : release.releasePageUrl,
      )
      return
    }

    setState({ kind: 'downloading', percent: 0, bytes: 0, total: release.apkSizeBytes ?? 0 })
    try {
      const apkPath = await downloadUpdateApk(release.apkDownloadUrl)
      const validation = await validateDownloadedApk(apkPath)

      if (validation.hasSignatureConflict) {
        setState({
          kind: 'signatureConflict',
          apkPath,
          message:
            validation.reason ||
            'The downloaded release was signed with a different key than your current build.',
          saved: false,
        })
        return
      }

      const allowed = await canInstallApk()
      if (allowed) {
        setState({ kind: 'ready', apkPath })
        const launched = await launchApkInstaller(apkPath)
        if (!launched && Platform.OS === 'android') {
          ToastAndroid.show("Tap 'Install Now' to complete update", ToastAndroid.SHORT)
        }
      } else {
        setState({ kind: 'needsPermission', apkPath })
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Download failed'
      if (msg.toLowerCase().includes('cancelled')) {
        setState({ kind: 'idle' })
        return
      }
      setState({ kind: 'failed', message: msg })
    }
  }

  async function handleSaveToDownloads(apkPath: string, message: string) {
    const ok = await copyApkToPublicDownloads(apkPath)
    if (ok) {
      setState({ kind: 'signatureConflict', apkPath, message, saved: true })
      if (Platform.OS === 'android') {
        ToastAndroid.show('Saved to Downloads/TomatoDispatch-android.apk', ToastAndroid.LONG)
      }
    } else if (Platform.OS === 'android') {
      ToastAndroid.show('Failed to copy APK to Downloads', ToastAndroid.SHORT)
    }
  }

  const title = (() => {
    switch (state.kind) {
      case 'downloading':
        return 'Downloading Update…'
      case 'ready':
        return 'Ready to Install'
      case 'needsPermission':
        return 'Permission Needed'
      case 'signatureConflict':
        return 'Signature Conflict'
      case 'failed':
        return 'Download Incomplete'
      default:
        return 'New Update Available'
    }
  })()

  return (
    <Modal
      visible={visible}
      transparent
      animationType="fade"
      onRequestClose={() => {
        if (state.kind !== 'downloading') onLater()
      }}
    >
      <View className="flex-1 items-center justify-center bg-black/75 px-5">
        <View className="w-full max-w-md rounded-3xl border border-white/15 bg-basalt p-6">
          {/* Icon badge */}
          <View className="items-center">
            <View className="h-14 w-14 items-center justify-center rounded-full border border-vermilion bg-vermilion/20">
              <IconDownload size={26} color="#e04a32" />
            </View>

            <Text className="mt-4 text-xl font-bold text-ivory">{title}</Text>

            {/* Version chips */}
            <View className="mt-2.5 flex-row items-center gap-2">
              <View className="rounded-md bg-white/10 px-2.5 py-1">
                <Text className="text-[11px] font-medium text-ivory/70">
                  Current: v{currentVersion}
                </Text>
              </View>
              <IconArrowRight size={12} color="#e04a32" />
              <View className="rounded-md border border-vermilion/60 bg-vermilion/20 px-2.5 py-1">
                <Text className="text-[11px] font-bold text-vermilion">
                  New: {release.tagName}
                </Text>
              </View>
            </View>
          </View>

          {/* Body by state */}
          <View className="mt-5">
            {state.kind === 'downloading' ? (
              <View className="rounded-xl border border-white/10 bg-obsidian p-4">
                <View className="flex-row items-center justify-between">
                  <Text className="text-xs font-semibold text-ivory">In-App Download</Text>
                  <Text className="text-xs font-bold text-vermilion">
                    {state.percent >= 0 ? `${state.percent}%` : '…'}
                  </Text>
                </View>
                <View className="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-white/10">
                  <View
                    style={{
                      width: `${state.percent >= 0 ? Math.min(100, state.percent) : 35}%`,
                    }}
                    className="h-full rounded-full bg-vermilion"
                  />
                </View>
                <Text className="mt-2 text-[11px] text-ivory/55">
                  {formatMegabytes(state.bytes)} /{' '}
                  {state.total > 0 ? formatMegabytes(state.total) : 'APK'} · Overwrites previous build
                </Text>
              </View>
            ) : state.kind === 'ready' ? (
              <View className="rounded-xl border border-mint/35 bg-obsidian p-4">
                <Text className="text-xs font-bold text-mint">Download complete</Text>
                <Text className="mt-1 text-xs leading-5 text-ivory/75">
                  Tap Install Now to open the Android installer and replace the old APK in place. Your saved session stays intact.
                </Text>
              </View>
            ) : state.kind === 'needsPermission' ? (
              <View className="rounded-xl border border-gold/40 bg-obsidian p-4">
                <Text className="text-xs font-bold text-gold">Install permission required</Text>
                <Text className="mt-1 text-xs leading-5 text-ivory/75">
                  Allow &ldquo;Install unknown apps&rdquo; for Tomato Dispatch in Android Settings, then return here and tap Install Now.
                </Text>
              </View>
            ) : state.kind === 'signatureConflict' ? (
              <View className="rounded-xl border border-gold/45 bg-obsidian p-4">
                <Text className="text-xs font-bold text-gold">Different signing key detected</Text>
                <Text className="mt-1 text-xs leading-5 text-ivory/75">{state.message}</Text>
                <Text className="mt-2 text-[11px] leading-4 text-gold">
                  1. Save to Downloads · 2. Uninstall the current build · 3. Install the saved APK once. Future updates install seamlessly in-app.
                </Text>
                {state.saved ? (
                  <Text className="mt-2 text-xs font-bold text-mint">
                    Saved to Downloads/TomatoDispatch-android.apk
                  </Text>
                ) : null}
              </View>
            ) : state.kind === 'failed' ? (
              <View className="rounded-xl border border-vermilion/45 bg-obsidian p-4">
                <Text className="text-xs font-bold text-vermilion">Could not finish download</Text>
                <Text className="mt-1 text-xs text-ivory/75">{state.message}</Text>
              </View>
            ) : (
              <View className="max-h-36 rounded-xl border border-white/10 bg-obsidian p-3.5">
                <ScrollView>
                  <Text className="text-xs font-semibold text-ivory">{release.releaseTitle}</Text>
                  <Text className="mt-1.5 text-xs leading-5 text-ivory/70">
                    {release.releaseNotes ||
                      '• Latest Tomato Dispatch mobile build from GitHub Releases.\n• Includes in-app update progress and signature checks.'}
                  </Text>
                </ScrollView>
              </View>
            )}
          </View>

          <Text className="mt-3 text-center text-[10px] text-ivory/50">
            {Platform.OS === 'android'
              ? 'Installs directly in-app — replaces the old APK without duplicate files.'
              : 'Opens GitHub Releases to download the latest iOS package.'}
          </Text>

          {/* Action buttons */}
          <View className="mt-5 gap-2.5">
            {state.kind === 'downloading' ? (
              <Pressable
                onPress={() => {
                  cancelUpdateDownload()
                  setState({ kind: 'idle' })
                }}
                className="items-center rounded-xl border border-white/20 py-3"
              >
                <Text className="text-xs font-semibold text-ivory/80">Cancel Download</Text>
              </Pressable>
            ) : state.kind === 'ready' ? (
              <View className="flex-row gap-2.5">
                <Pressable
                  onPress={onDismiss}
                  className="flex-1 items-center rounded-xl border border-white/20 py-3"
                >
                  <Text className="text-xs font-semibold text-ivory/80">Close</Text>
                </Pressable>
                <Pressable
                  onPress={() => void launchApkInstaller(state.apkPath)}
                  className="flex-[1.3] items-center rounded-xl bg-vermilion py-3"
                >
                  <Text className="text-xs font-bold text-ivory">Install Now</Text>
                </Pressable>
              </View>
            ) : state.kind === 'needsPermission' ? (
              <View className="flex-row gap-2.5">
                <Pressable
                  onPress={onLater}
                  className="flex-1 items-center rounded-xl border border-white/20 py-3"
                >
                  <Text className="text-xs font-semibold text-ivory/80">Later</Text>
                </Pressable>
                <Pressable
                  onPress={() => {
                    void requestInstallPermission().then(() => {
                      setState({ kind: 'ready', apkPath: state.apkPath })
                    })
                  }}
                  className="flex-[1.3] items-center rounded-xl bg-vermilion py-3"
                >
                  <Text className="text-xs font-bold text-ivory">Allow &amp; Install</Text>
                </Pressable>
              </View>
            ) : state.kind === 'signatureConflict' ? (
              <View className="gap-2">
                <View className="flex-row gap-2.5">
                  <Pressable
                    onPress={() => void handleSaveToDownloads(state.apkPath, state.message)}
                    className="flex-[1.3] items-center rounded-xl bg-vermilion py-3"
                  >
                    <Text className="text-xs font-bold text-ivory">
                      {state.saved ? 'Saved to Downloads' : 'Save to Downloads'}
                    </Text>
                  </Pressable>
                  <Pressable
                    onPress={() => void launchApkInstaller(state.apkPath)}
                    className="flex-1 items-center rounded-xl border border-white/20 py-3"
                  >
                    <Text className="text-xs font-semibold text-ivory/80">Try Install</Text>
                  </Pressable>
                </View>
                <Pressable onPress={onDismiss} className="items-center py-2">
                  <Text className="text-xs text-ivory/60">Dismiss</Text>
                </Pressable>
              </View>
            ) : state.kind === 'failed' ? (
              <View className="flex-row gap-2.5">
                <Pressable
                  onPress={() => void Linking.openURL(release.apkDownloadUrl)}
                  className="flex-1 items-center rounded-xl border border-white/20 py-3"
                >
                  <Text className="text-xs font-semibold text-ivory/80">Browser</Text>
                </Pressable>
                <Pressable
                  onPress={() => void startDownload()}
                  className="flex-[1.3] items-center rounded-xl bg-vermilion py-3"
                >
                  <Text className="text-xs font-bold text-ivory">Retry</Text>
                </Pressable>
              </View>
            ) : (
              <View className="flex-row gap-2.5">
                <Pressable
                  onPress={onLater}
                  className="flex-1 items-center rounded-xl border border-white/20 py-3"
                >
                  <Text className="text-xs font-semibold text-ivory/80">Later</Text>
                </Pressable>
                <Pressable
                  onPress={() => void startDownload()}
                  className="flex-[1.3] items-center rounded-xl bg-vermilion py-3"
                >
                  <Text className="text-xs font-bold text-ivory">
                    {Platform.OS === 'android' ? 'Update Now' : 'View Release'}
                  </Text>
                </Pressable>
              </View>
            )}
          </View>
        </View>
      </View>
    </Modal>
  )
}
