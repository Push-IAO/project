import './global.css'
import * as Notifications from 'expo-notifications'
import { StatusBar } from 'expo-status-bar'
import React, { useCallback, useEffect, useState } from 'react'
import { Alert, Platform, Pressable, Text, ToastAndroid, View } from 'react-native'
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context'
import { AppStoreProvider, useAppStore } from './src/lib/store'
import type { AppReleaseInfo, TabKey } from './src/lib/types'
import {
  checkLatestRelease,
  configureUpdateNotifications,
  getInstalledVersion,
  notifyUpdateAvailable,
  snoozeReleaseTag,
} from './src/lib/updater'
import { AuthModal } from './src/components/AuthModal'
import {
  BrandMark,
  IconActivity,
  IconBike,
  IconBook,
  IconMap,
  IconPackage,
} from './src/components/Icons'
import { StatusPill } from './src/components/StatusPill'
import { UpdateModal } from './src/components/UpdateModal'
import { DispatchScreen } from './src/screens/DispatchScreen'
import { DocsScreen } from './src/screens/DocsScreen'
import { OpsScreen } from './src/screens/OpsScreen'
import { OrdersScreen } from './src/screens/OrdersScreen'
import { RiderScreen } from './src/screens/RiderScreen'

const TABS: Array<{
  key: TabKey
  label: string
  renderIcon: (color: string) => React.ReactNode
}> = [
  { key: 'dispatch', label: 'Dispatch', renderIcon: (c) => <IconMap size={19} color={c} /> },
  { key: 'orders', label: 'Orders', renderIcon: (c) => <IconPackage size={19} color={c} /> },
  { key: 'rider', label: 'Rider', renderIcon: (c) => <IconBike size={19} color={c} /> },
  { key: 'ops', label: 'Ops', renderIcon: (c) => <IconActivity size={19} color={c} /> },
  { key: 'docs', label: 'Docs', renderIcon: (c) => <IconBook size={19} color={c} /> },
]

function showToast(message: string) {
  if (Platform.OS === 'android') {
    ToastAndroid.show(message, ToastAndroid.SHORT)
  } else {
    Alert.alert('Updates', message)
  }
}

function AppShell() {
  const {
    activeTab,
    setActiveTab,
    authModalOpen,
    setAuthModalOpen,
    session,
    evalActors,
    health,
    refreshHealth,
  } = useAppStore()

  const [updateRelease, setUpdateRelease] = useState<AppReleaseInfo | null>(null)
  const [updateModalOpen, setUpdateModalOpen] = useState(false)

  const runUpdateCheck = useCallback(async (manual = false) => {
    try {
      const info = await checkLatestRelease({ ignoreSnooze: manual })
      if (info && info.isNewer) {
        setUpdateRelease(info)
        setUpdateModalOpen(true)
        await notifyUpdateAvailable(info)
      } else if (manual) {
        showToast(`You are up to date (v${getInstalledVersion()})`)
      }
    } catch {
      if (manual) {
        showToast('Could not check GitHub Releases right now.')
      }
    }
  }, [])

  // Health polling + notification setup + periodic update checks.
  useEffect(() => {
    void refreshHealth()
    void configureUpdateNotifications()
    void runUpdateCheck(false)

    const healthInterval = setInterval(() => void refreshHealth(), 60_000)
    const updateInterval = setInterval(() => void runUpdateCheck(false), 15 * 60_000)

    // Tapping an update notification opens the in-app update modal directly.
    const notifSub = Notifications.addNotificationResponseReceivedListener((response) => {
      const data = response.notification.request.content.data as { type?: string } | undefined
      if (data?.type === 'app_update') {
        void runUpdateCheck(true)
      }
    })

    return () => {
      clearInterval(healthInterval)
      clearInterval(updateInterval)
      notifSub.remove()
    }
  }, [refreshHealth, runUpdateCheck])

  return (
    <SafeAreaView edges={['top', 'bottom']} className="flex-1 bg-basalt">
      <StatusBar style="light" />

      {/* Top Dark Basalt Header */}
      <View className="flex-row items-center justify-between border-b border-white/10 bg-basalt px-4 py-3">
        <Pressable onPress={() => setActiveTab('dispatch')} className="flex-row items-center gap-2">
          <BrandMark size={24} color="#e04a32" />
          <Text className="text-base font-semibold tracking-tight text-ivory">Tomato</Text>
        </Pressable>

        <View className="flex-row items-center gap-2">
          <Pressable onPress={() => void refreshHealth()}>
            <StatusPill
              tone={
                health.status === 'up'
                  ? 'dark-sage'
                  : health.status === 'down'
                    ? 'dark-tomato'
                    : 'dark-saffron'
              }
              dot
            >
              {health.status === 'up'
                ? `API Up${health.latencyMs != null ? ` · ${health.latencyMs}ms` : ''}`
                : health.status === 'down'
                  ? 'API Down'
                  : 'Checking'}
            </StatusPill>
          </Pressable>

          <Pressable
            onPress={() => setAuthModalOpen(true)}
            className="rounded-lg border border-white/20 bg-white/10 px-2.5 py-1.5"
          >
            <Text className="text-[11px] font-semibold text-ivory">
              {session
                ? session.displayName.split(' ')[0]
                : evalActors
                  ? 'Sandbox'
                  : 'Connect'}
            </Text>
          </Pressable>
        </View>
      </View>

      {/* Active Screen */}
      <View className="flex-1 bg-parchment">
        {activeTab === 'dispatch' ? (
          <DispatchScreen onCheckUpdates={() => void runUpdateCheck(true)} />
        ) : null}
        {activeTab === 'orders' ? <OrdersScreen /> : null}
        {activeTab === 'rider' ? <RiderScreen /> : null}
        {activeTab === 'ops' ? <OpsScreen /> : null}
        {activeTab === 'docs' ? <DocsScreen /> : null}
      </View>

      {/* Bottom Tab Bar */}
      <View className="flex-row border-t border-white/10 bg-basalt px-2 pb-1 pt-2">
        {TABS.map((tab) => {
          const active = activeTab === tab.key
          const color = active ? '#e04a32' : 'rgba(250,246,239,0.58)'
          return (
            <Pressable
              key={tab.key}
              onPress={() => setActiveTab(tab.key)}
              className="flex-1 items-center gap-1 py-1"
            >
              {tab.renderIcon(color)}
              <Text
                style={{ color }}
                className={`text-[10px] ${active ? 'font-bold' : 'font-medium'}`}
              >
                {tab.label}
              </Text>
            </Pressable>
          )
        })}
      </View>

      <AuthModal open={authModalOpen} onClose={() => setAuthModalOpen(false)} />

      <UpdateModal
        visible={updateModalOpen}
        release={updateRelease}
        onLater={() => {
          if (updateRelease) {
            void snoozeReleaseTag(updateRelease.tagName)
          }
          setUpdateModalOpen(false)
        }}
        onDismiss={() => setUpdateModalOpen(false)}
      />
    </SafeAreaView>
  )
}

export default function App() {
  return (
    <SafeAreaProvider>
      <AppStoreProvider>
        <AppShell />
      </AppStoreProvider>
    </SafeAreaProvider>
  )
}
