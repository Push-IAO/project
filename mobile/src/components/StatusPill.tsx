import React from 'react'
import { Text, View } from 'react-native'

export type PillTone =
  | 'neutral'
  | 'sage'
  | 'saffron'
  | 'tomato'
  | 'dark-sage'
  | 'dark-saffron'
  | 'dark-tomato'
  | 'dark-neutral'

interface StatusPillProps {
  tone?: PillTone
  dot?: boolean
  children: React.ReactNode
}

const TONE_STYLES: Record<PillTone, { bg: string; border: string; text: string; dot: string }> = {
  neutral: {
    bg: 'rgba(234,226,212,0.85)',
    border: 'rgba(23,20,18,0.12)',
    text: '#171412',
    dot: '#706860',
  },
  sage: {
    bg: 'rgba(36,97,75,0.12)',
    border: 'rgba(36,97,75,0.28)',
    text: '#24614b',
    dot: '#24614b',
  },
  saffron: {
    bg: 'rgba(184,109,10,0.14)',
    border: 'rgba(184,109,10,0.32)',
    text: '#9a5b08',
    dot: '#b86d0a',
  },
  tomato: {
    bg: 'rgba(201,56,36,0.12)',
    border: 'rgba(201,56,36,0.30)',
    text: '#b12f1d',
    dot: '#c93824',
  },
  'dark-sage': {
    bg: 'rgba(70,181,139,0.16)',
    border: 'rgba(70,181,139,0.38)',
    text: '#6dd1ab',
    dot: '#46b58b',
  },
  'dark-saffron': {
    bg: 'rgba(230,162,52,0.16)',
    border: 'rgba(230,162,52,0.40)',
    text: '#f0bd62',
    dot: '#e6a234',
  },
  'dark-tomato': {
    bg: 'rgba(224,74,50,0.18)',
    border: 'rgba(224,74,50,0.42)',
    text: '#ff8a75',
    dot: '#e04a32',
  },
  'dark-neutral': {
    bg: 'rgba(250,246,239,0.10)',
    border: 'rgba(250,246,239,0.18)',
    text: '#faf6ef',
    dot: '#d4cdc2',
  },
}

export function StatusPill({ tone = 'neutral', dot = false, children }: StatusPillProps) {
  const s = TONE_STYLES[tone]
  return (
    <View
      style={{
        backgroundColor: s.bg,
        borderColor: s.border,
        borderWidth: 1,
      }}
      className="flex-row items-center self-start rounded-full px-2.5 py-1"
    >
      {dot ? (
        <View
          style={{ backgroundColor: s.dot }}
          className="mr-1.5 h-1.5 w-1.5 rounded-full"
        />
      ) : null}
      <Text style={{ color: s.text }} className="text-[11px] font-semibold">
        {children}
      </Text>
    </View>
  )
}
