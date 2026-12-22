import React, { useState } from 'react'
import {
  KeyboardAvoidingView,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  Text,
  TextInput,
  View,
} from 'react-native'
import { loginActor, registerActor, spawnEvalActors } from '../lib/api'
import { formatError } from '../lib/format'
import { CITY_CENTER } from '../lib/sampleData'
import { useAppStore } from '../lib/store'
import type { Role } from '../lib/types'
import { IconClose } from './Icons'

interface AuthModalProps {
  open: boolean
  onClose: () => void
}

type ModalTab = 'eval' | 'login' | 'register'

const ROLES: Role[] = ['CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN']

export function AuthModal({ open, onClose }: AuthModalProps) {
  const {
    session,
    evalActors,
    setSession,
    setEvalActors,
    setSelectedRiderId,
    setMode,
    clearWorkspace,
  } = useAppStore()

  const [tab, setTab] = useState<ModalTab>('eval')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  const [riderCount, setRiderCount] = useState('2')
  const [restCount, setRestCount] = useState('1')
  const [custCount, setCustCount] = useState('1')
  const [capacity, setCapacity] = useState('2')

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [role, setRole] = useState<Role>('CUSTOMER')

  async function handleSpawnEval() {
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      const res = await spawnEvalActors({
        riders: Math.max(1, Number.parseInt(riderCount, 10) || 2),
        restaurants: Math.max(1, Number.parseInt(restCount, 10) || 1),
        customers: Math.max(1, Number.parseInt(custCount, 10) || 1),
        near: CITY_CENTER,
        rider_capacity: Math.max(1, Number.parseInt(capacity, 10) || 2),
      })
      setEvalActors(res.data)
      if (res.data.riders[0]) setSelectedRiderId(res.data.riders[0].id)
      setMode('live')
      setNotice(
        `Spawned ${res.data.riders.length} riders, ${res.data.restaurants.length} kitchens, ${res.data.customers.length} customers in ${res.elapsedMs} ms.`,
      )
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function handleLogin() {
    if (!email.trim() || !password) {
      setError('Enter both email and password.')
      return
    }
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      const res = await loginActor(email.trim(), password)
      setSession({
        id: res.data.id,
        email: res.data.email,
        displayName: res.data.display_name,
        role: res.data.role,
        token: res.data.token,
      })
      setMode('live')
      setNotice(`Signed in as ${res.data.display_name} (${res.data.role}).`)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  async function handleRegister() {
    if (!displayName.trim() || !email.trim() || password.length < 6) {
      setError('Provide display name, email, and a password (6+ characters).')
      return
    }
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      const res = await registerActor({
        email: email.trim(),
        password,
        display_name: displayName.trim(),
        role,
        ...(role === 'RIDER' ? { vehicle_capacity: 2 } : {}),
      })
      setSession({
        id: res.data.id,
        email: res.data.email,
        displayName: res.data.display_name,
        role: res.data.role,
        token: res.data.token,
      })
      setMode('live')
      setNotice(`Created ${res.data.role} account for ${res.data.display_name}.`)
    } catch (err) {
      setError(formatError(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <Modal visible={open} animationType="slide" transparent onRequestClose={onClose}>
      <KeyboardAvoidingView
        behavior={Platform.OS === 'ios' ? 'padding' : undefined}
        className="flex-1 justify-end bg-black/65"
      >
        <View className="max-h-[88%] rounded-t-3xl border-t border-white/10 bg-linen">
          {/* Header */}
          <View className="flex-row items-center justify-between border-b border-espresso/10 px-5 py-4">
            <View>
              <Text className="text-base font-semibold text-espresso">Connect to Live Backend</Text>
              <Text className="text-xs text-mineral">Eval sandbox or JWT account session</Text>
            </View>
            <Pressable
              onPress={onClose}
              className="h-9 w-9 items-center justify-center rounded-full bg-sand"
            >
              <IconClose size={18} color="#171412" />
            </Pressable>
          </View>

          <ScrollView contentContainerClassName="gap-4 p-5 pb-8">
            {/* Tabs */}
            <View className="flex-row rounded-xl border border-espresso/10 bg-sand p-1">
              {(
                [
                  { key: 'eval', label: 'Eval Sandbox' },
                  { key: 'login', label: 'Sign In' },
                  { key: 'register', label: 'Register' },
                ] as const
              ).map((item) => (
                <Pressable
                  key={item.key}
                  onPress={() => {
                    setTab(item.key)
                    setError(null)
                    setNotice(null)
                  }}
                  className={`flex-1 items-center rounded-lg py-2 ${
                    tab === item.key ? 'bg-linen' : ''
                  }`}
                >
                  <Text
                    className={`text-xs font-semibold ${
                      tab === item.key ? 'text-espresso' : 'text-mineral'
                    }`}
                  >
                    {item.label}
                  </Text>
                </Pressable>
              ))}
            </View>

            {tab === 'eval' ? (
              <View className="gap-3">
                <Text className="text-xs leading-5 text-mineral">
                  Calls <Text className="font-semibold text-espresso">POST /api/eval/actors</Text> near
                  Bangalore (12.9716, 77.5946) and switches the app into live mode with ready-to-use JWTs.
                </Text>
                <View className="flex-row gap-3">
                  <LabeledInput label="Riders" value={riderCount} onChangeText={setRiderCount} numeric />
                  <LabeledInput label="Kitchens" value={restCount} onChangeText={setRestCount} numeric />
                </View>
                <View className="flex-row gap-3">
                  <LabeledInput label="Customers" value={custCount} onChangeText={setCustCount} numeric />
                  <LabeledInput label="Capacity" value={capacity} onChangeText={setCapacity} numeric />
                </View>
                <Pressable
                  disabled={busy}
                  onPress={() => void handleSpawnEval()}
                  className={`mt-1 items-center rounded-xl bg-vermilion py-3.5 ${busy ? 'opacity-60' : ''}`}
                >
                  <Text className="text-sm font-semibold text-ivory">
                    {busy ? 'Spawning actors…' : 'Spawn Actors & Go Live'}
                  </Text>
                </Pressable>
              </View>
            ) : null}

            {tab === 'login' ? (
              <View className="gap-3">
                <LabeledInput
                  label="Email"
                  value={email}
                  onChangeText={setEmail}
                  placeholder="you@example.com"
                />
                <LabeledInput
                  label="Password"
                  value={password}
                  onChangeText={setPassword}
                  placeholder="••••••••"
                  secureTextEntry
                />
                <Pressable
                  disabled={busy}
                  onPress={() => void handleLogin()}
                  className={`mt-1 items-center rounded-xl bg-basalt py-3.5 ${busy ? 'opacity-60' : ''}`}
                >
                  <Text className="text-sm font-semibold text-ivory">
                    {busy ? 'Signing in…' : 'Sign In'}
                  </Text>
                </Pressable>
              </View>
            ) : null}

            {tab === 'register' ? (
              <View className="gap-3">
                <LabeledInput
                  label="Display Name"
                  value={displayName}
                  onChangeText={setDisplayName}
                  placeholder="Asha Verma"
                />
                <LabeledInput
                  label="Email"
                  value={email}
                  onChangeText={setEmail}
                  placeholder="asha@example.com"
                />
                <LabeledInput
                  label="Password"
                  value={password}
                  onChangeText={setPassword}
                  placeholder="Minimum 6 characters"
                  secureTextEntry
                />
                <View>
                  <Text className="mb-1.5 text-xs font-medium text-mineral">Role</Text>
                  <View className="flex-row flex-wrap gap-2">
                    {ROLES.map((r) => (
                      <Pressable
                        key={r}
                        onPress={() => setRole(r)}
                        className={`rounded-full border px-3 py-1.5 ${
                          role === r ? 'border-espresso bg-espresso' : 'border-espresso/20 bg-sand'
                        }`}
                      >
                        <Text
                          className={`text-[11px] font-semibold ${
                            role === r ? 'text-ivory' : 'text-espresso'
                          }`}
                        >
                          {r}
                        </Text>
                      </Pressable>
                    ))}
                  </View>
                </View>
                <Pressable
                  disabled={busy}
                  onPress={() => void handleRegister()}
                  className={`mt-1 items-center rounded-xl bg-vermilion py-3.5 ${busy ? 'opacity-60' : ''}`}
                >
                  <Text className="text-sm font-semibold text-ivory">
                    {busy ? 'Creating account…' : 'Create Account'}
                  </Text>
                </Pressable>
              </View>
            ) : null}

            {error ? (
              <View className="rounded-xl border border-tomato/30 bg-tomato/10 p-3">
                <Text className="text-xs text-tomato">{error}</Text>
              </View>
            ) : null}
            {notice ? (
              <View className="rounded-xl border border-sage/30 bg-sage/10 p-3">
                <Text className="text-xs font-medium text-sage">{notice}</Text>
              </View>
            ) : null}

            {session || evalActors ? (
              <View className="mt-2 gap-2 border-t border-espresso/10 pt-4">
                <Text className="text-xs text-mineral">
                  {session ? `Signed in: ${session.email} (${session.role})` : 'Eval sandbox active'}
                </Text>
                <Pressable
                  onPress={() => {
                    clearWorkspace()
                    setNotice('Reset to sample mode.')
                  }}
                  className="items-center rounded-xl border border-espresso/20 bg-sand py-2.5"
                >
                  <Text className="text-xs font-semibold text-espresso">Reset to Sample Preview</Text>
                </Pressable>
              </View>
            ) : null}
          </ScrollView>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  )
}

function LabeledInput({
  label,
  value,
  onChangeText,
  placeholder,
  secureTextEntry = false,
  numeric = false,
}: {
  label: string
  value: string
  onChangeText: (v: string) => void
  placeholder?: string
  secureTextEntry?: boolean
  numeric?: boolean
}) {
  return (
    <View className="flex-1">
      <Text className="mb-1 text-xs font-medium text-mineral">{label}</Text>
      <TextInput
        value={value}
        onChangeText={onChangeText}
        placeholder={placeholder}
        placeholderTextColor="#706860"
        autoCapitalize="none"
        secureTextEntry={secureTextEntry}
        keyboardType={numeric ? 'number-pad' : 'default'}
        className="rounded-xl border border-espresso/20 bg-linen px-3 py-2.5 text-sm text-espresso"
      />
    </View>
  )
}
