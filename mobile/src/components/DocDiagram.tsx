import * as Clipboard from 'expo-clipboard'
import React, { useEffect, useMemo, useState } from 'react'
import { ActivityIndicator, Image, Linking, Pressable, ScrollView, Text, View } from 'react-native'
import { SvgUri } from 'react-native-svg'
import { IconCopy, IconExternal } from './Icons'

const BASE64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'

// Pure-JS UTF-8 -> base64url encoder (zero native deps, safe on Hermes/Android/iOS).
export function utf8ToBase64Url(input: string): string {
  const bytes: number[] = []
  for (let i = 0; i < input.length; i++) {
    let code = input.charCodeAt(i)
    if (code >= 0xd800 && code <= 0xdbff && i + 1 < input.length) {
      const next = input.charCodeAt(i + 1)
      if (next >= 0xdc00 && next <= 0xdfff) {
        code = ((code - 0xd800) << 10) + (next - 0xdc00) + 0x10000
        i++
      }
    }
    if (code < 0x80) {
      bytes.push(code)
    } else if (code < 0x800) {
      bytes.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f))
    } else if (code < 0x10000) {
      bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f))
    } else {
      bytes.push(
        0xf0 | (code >> 18),
        0x80 | ((code >> 12) & 0x3f),
        0x80 | ((code >> 6) & 0x3f),
        0x80 | (code & 0x3f),
      )
    }
  }

  let out = ''
  for (let i = 0; i < bytes.length; i += 3) {
    const a = bytes[i]
    const b = i + 1 < bytes.length ? bytes[i + 1] : 0
    const c = i + 2 < bytes.length ? bytes[i + 2] : 0
    const triple = (a << 16) | (b << 8) | c
    out += BASE64_CHARS[(triple >> 18) & 0x3f]
    out += BASE64_CHARS[(triple >> 12) & 0x3f]
    out += i + 1 < bytes.length ? BASE64_CHARS[(triple >> 6) & 0x3f] : '='
    out += i + 2 < bytes.length ? BASE64_CHARS[triple & 0x3f] : '='
  }
  return out.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

export function buildMermaidImageUrl(code: string): string {
  const encoded = utf8ToBase64Url(code.trim())
  return `https://mermaid.ink/img/${encoded}?type=png&bgColor=faf6ef`
}

interface MermaidDiagramProps {
  code: string
}

export function MermaidDiagram({ code }: MermaidDiagramProps) {
  const url = useMemo(() => buildMermaidImageUrl(code), [code])
  const [showCode, setShowCode] = useState(false)
  const [loading, setLoading] = useState(true)
  const [failed, setFailed] = useState(false)
  const [aspect, setAspect] = useState(1.65)
  const [copied, setCopied] = useState(false)

  useEffect(() => {
    setLoading(true)
    setFailed(false)
    let cancelled = false
    Image.getSize(
      url,
      (w, h) => {
        if (!cancelled && w > 0 && h > 0) {
          setAspect(Math.max(0.45, Math.min(3.5, w / h)))
        }
      },
      () => {
        // Error handler on <Image> handles UI fallback cleanly.
      },
    )
    return () => {
      cancelled = true
    }
  }, [url])

  async function handleCopy() {
    await Clipboard.setStringAsync(code)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <View className="overflow-hidden rounded-xl border border-espresso/15 bg-sand/40">
      <View className="flex-row items-center justify-between border-b border-espresso/10 bg-sand/80 px-3 py-1.5">
        <Text className="text-[10px] font-semibold uppercase tracking-wide text-espresso">
          Mermaid Diagram
        </Text>
        <View className="flex-row items-center gap-2">
          <Pressable
            onPress={() => setShowCode((v) => !v)}
            className="rounded border border-espresso/15 bg-linen px-2 py-0.5"
          >
            <Text className="text-[10px] font-semibold text-espresso">
              {showCode ? 'Diagram' : 'Code'}
            </Text>
          </Pressable>
          <Pressable
            onPress={() => void handleCopy()}
            className="flex-row items-center gap-1 rounded border border-espresso/15 bg-linen px-2 py-0.5"
          >
            <IconCopy size={10} color="#171412" />
            <Text className="text-[10px] font-semibold text-espresso">
              {copied ? 'Copied' : 'Copy'}
            </Text>
          </Pressable>
          <Pressable
            onPress={() => void Linking.openURL(url)}
            className="flex-row items-center gap-1 rounded bg-basalt px-2 py-0.5"
          >
            <Text className="text-[10px] font-semibold text-ivory">Open</Text>
            <IconExternal size={9} color="#faf6ef" />
          </Pressable>
        </View>
      </View>

      {showCode || failed ? (
        <View className="bg-basalt p-3">
          {failed && !showCode && (
            <View className="mb-2 flex-row items-center justify-between rounded bg-white/10 px-2.5 py-1.5">
              <Text className="flex-1 text-[10px] text-ivory/80">
                Diagram preview unavailable offline. Showing Mermaid source.
              </Text>
              <Pressable
                onPress={() => {
                  setFailed(false)
                  setLoading(true)
                }}
                className="ml-2 rounded bg-tomato px-2 py-0.5"
              >
                <Text className="text-[10px] font-semibold text-ivory">Retry</Text>
              </Pressable>
            </View>
          )}
          <ScrollView horizontal>
            <Text className="font-mono text-[11px] leading-5 text-ivory">{code}</Text>
          </ScrollView>
        </View>
      ) : (
        <View className="bg-[#faf6ef] p-2">
          {loading && (
            <View className="items-center justify-center py-8">
              <ActivityIndicator size="small" color="#c93824" />
              <Text className="mt-2 text-[11px] text-mineral">Rendering diagram…</Text>
            </View>
          )}
          <ScrollView horizontal showsHorizontalScrollIndicator>
            <Image
              source={{ uri: url }}
              resizeMode="contain"
              onLoadEnd={() => setLoading(false)}
              onError={() => {
                setLoading(false)
                setFailed(true)
              }}
              style={{
                width: Math.max(300, Math.min(900, Math.round(220 * aspect))),
                height: loading ? 1 : 220,
              }}
            />
          </ScrollView>
        </View>
      )}
    </View>
  )
}

interface MarkdownImageProps {
  alt: string
  uri: string
  compact?: boolean
}

export function MarkdownImage({ alt, uri, compact = false }: MarkdownImageProps) {
  const isSvg = /\.svg(\?.*)?$/i.test(uri)
  const [loading, setLoading] = useState(!isSvg)
  const [failed, setFailed] = useState(false)
  const [aspect, setAspect] = useState(isSvg ? 1.07 : 1.6)

  useEffect(() => {
    setFailed(false)
    if (isSvg) {
      setLoading(false)
      return
    }
    setLoading(true)
    let cancelled = false
    Image.getSize(
      uri,
      (w, h) => {
        if (!cancelled && w > 0 && h > 0) {
          setAspect(Math.max(0.45, Math.min(3.2, w / h)))
        }
      },
      () => {},
    )
    return () => {
      cancelled = true
    }
  }, [uri, isSvg])

  const height = compact ? 130 : isSvg ? 340 : 210
  const width = compact ? 200 : Math.max(280, Math.round(height * aspect))

  return (
    <View className="overflow-hidden rounded-xl border border-espresso/15 bg-[#faf6ef]">
      <View className="flex-row items-center justify-between gap-2 border-b border-espresso/10 bg-sand/70 px-3 py-1.5">
        <Text numberOfLines={1} className="flex-1 text-[10px] font-semibold text-espresso">
          {alt || (isSvg ? 'SVG Diagram' : 'Image')}
        </Text>
        <Pressable
          onPress={() => void Linking.openURL(uri)}
          className="flex-row items-center gap-1 rounded bg-basalt px-2 py-0.5"
        >
          <Text className="text-[10px] font-semibold text-ivory">Full</Text>
          <IconExternal size={9} color="#faf6ef" />
        </Pressable>
      </View>

      {failed ? (
        <View className="items-center justify-center px-3 py-5">
          <Text className="text-center text-[11px] text-mineral">
            Could not load image ({alt || uri}). Tap Full to open in browser.
          </Text>
        </View>
      ) : isSvg ? (
        <ScrollView horizontal showsHorizontalScrollIndicator contentContainerStyle={{ padding: 8 }}>
          <View style={{ width: 680, height: 636 }}>
            <SvgUri
              uri={uri}
              width="680"
              height="636"
              onError={() => setFailed(true)}
            />
          </View>
        </ScrollView>
      ) : (
        <View className="items-center justify-center p-2">
          {loading && (
            <View className="items-center justify-center py-6">
              <ActivityIndicator size="small" color="#c93824" />
            </View>
          )}
          <Image
            source={{ uri }}
            resizeMode="contain"
            onLoadEnd={() => setLoading(false)}
            onError={() => {
              setLoading(false)
              setFailed(true)
            }}
            style={{ width, height: loading ? 1 : height }}
          />
        </View>
      )}
    </View>
  )
}
