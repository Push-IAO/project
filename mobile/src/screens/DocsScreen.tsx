import * as Clipboard from 'expo-clipboard'
import React, { useMemo, useState } from 'react'
import { Linking, Pressable, ScrollView, Text, TextInput, View } from 'react-native'
import { API_BASE_URL } from '../lib/api'
import { filterDocs, getDocById, resolveRelativeDocLink } from '../lib/docsIndex'
import { useAppStore } from '../lib/store'
import { IconCopy, IconExternal, IconSearch } from '../components/Icons'

const REPO_BLOB_BASE = 'https://github.com/Push-IAO/project/blob/main'

type Block =
  | { kind: 'h1' | 'h2' | 'h3'; text: string }
  | { kind: 'p'; text: string }
  | { kind: 'li'; text: string; ordered: boolean }
  | { kind: 'quote'; text: string }
  | { kind: 'code'; lang: string; code: string }
  | { kind: 'table'; rows: string[][] }
  | { kind: 'hr' }

function parseMarkdownBlocks(raw: string): Block[] {
  const lines = raw.replace(/\r\n/g, '\n').split('\n')
  const blocks: Block[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]
    const trimmed = line.trim()

    if (!trimmed) {
      i++
      continue
    }

    // Fenced code block
    if (trimmed.startsWith('```')) {
      const lang = trimmed.slice(3).trim()
      const codeLines: string[] = []
      i++
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        codeLines.push(lines[i])
        i++
      }
      i++
      blocks.push({ kind: 'code', lang, code: codeLines.join('\n') })
      continue
    }

    // Horizontal rule
    if (/^[-*_]{3,}$/.test(trimmed)) {
      blocks.push({ kind: 'hr' })
      i++
      continue
    }

    // Headings
    if (trimmed.startsWith('### ')) {
      blocks.push({ kind: 'h3', text: trimmed.slice(4) })
      i++
      continue
    }
    if (trimmed.startsWith('## ')) {
      blocks.push({ kind: 'h2', text: trimmed.slice(3) })
      i++
      continue
    }
    if (trimmed.startsWith('# ')) {
      blocks.push({ kind: 'h1', text: trimmed.slice(2) })
      i++
      continue
    }

    // Blockquote
    if (trimmed.startsWith('>')) {
      const qLines: string[] = []
      while (i < lines.length && lines[i].trim().startsWith('>')) {
        qLines.push(lines[i].trim().replace(/^>\s?/, ''))
        i++
      }
      blocks.push({ kind: 'quote', text: qLines.join('\n') })
      continue
    }

    // Table
    if (trimmed.includes('|') && i + 1 < lines.length && /^\|?[\s:|-]+\|/.test(lines[i + 1].trim())) {
      const tableRows: string[][] = []
      const parseRow = (r: string) =>
        r
          .trim()
          .replace(/^\|/, '')
          .replace(/\|$/, '')
          .split('|')
          .map((c) => c.trim())
      tableRows.push(parseRow(lines[i]))
      i += 2 // skip separator line
      while (i < lines.length && lines[i].trim().includes('|')) {
        tableRows.push(parseRow(lines[i]))
        i++
      }
      blocks.push({ kind: 'table', rows: tableRows })
      continue
    }

    // Bullet / ordered lists
    if (/^[-*+]\s+/.test(trimmed)) {
      blocks.push({ kind: 'li', text: trimmed.replace(/^[-*+]\s+/, ''), ordered: false })
      i++
      continue
    }
    if (/^\d+\.\s+/.test(trimmed)) {
      blocks.push({ kind: 'li', text: trimmed.replace(/^\d+\.\s+/, ''), ordered: true })
      i++
      continue
    }

    // Skip raw HTML image/div lines cleanly
    if (trimmed.startsWith('<') && trimmed.endsWith('>')) {
      i++
      continue
    }

    // Paragraph (join contiguous plain lines)
    const pLines: string[] = [trimmed]
    i++
    while (
      i < lines.length &&
      lines[i].trim() !== '' &&
      !lines[i].trim().startsWith('#') &&
      !lines[i].trim().startsWith('```') &&
      !lines[i].trim().startsWith('>') &&
      !/^[-*+]\s+/.test(lines[i].trim()) &&
      !/^\d+\.\s+/.test(lines[i].trim()) &&
      !lines[i].trim().startsWith('|')
    ) {
      pLines.push(lines[i].trim())
      i++
    }
    blocks.push({ kind: 'p', text: pLines.join(' ') })
  }

  return blocks
}

function cleanInlineMarkdown(input: string): string {
  return input
    .replace(/!\[([^\]]*)\]\([^)]+\)/g, '$1')
    .replace(/\[([^\]]+)\]\(([^)]+)\)/g, '$1')
    .replace(/\*\*([^*]+)\*\*/g, '$1')
    .replace(/`([^`]+)`/g, '$1')
}

export function DocsScreen() {
  const { activeDocId, setActiveDocId } = useAppStore()
  const [query, setQuery] = useState('')
  const [copiedIdx, setCopiedIdx] = useState<number | null>(null)

  const matchingDocs = useMemo(() => filterDocs(query), [query])
  const currentDoc = useMemo(() => getDocById(activeDocId), [activeDocId])
  const blocks = useMemo(() => parseMarkdownBlocks(currentDoc.content), [currentDoc.content])

  async function copyCode(code: string, idx: number) {
    await Clipboard.setStringAsync(code)
    setCopiedIdx(idx)
    setTimeout(() => setCopiedIdx((cur) => (cur === idx ? null : cur)), 1500)
  }

  function renderRichText(raw: string, baseClass: string) {
    // Support inline [label](href) links resolving relative docs or opening external URLs.
    const parts: React.ReactNode[] = []
    const regex = /\[([^\]]+)\]\(([^)]+)\)/g
    let last = 0
    let match: RegExpExecArray | null
    let key = 0

    while ((match = regex.exec(raw)) !== null) {
      if (match.index > last) {
        parts.push(cleanInlineMarkdown(raw.slice(last, match.index)))
      }
      const label = match[1]
      const href = match[2]
      const docTarget = resolveRelativeDocLink(href, currentDoc.sourcePath)
      parts.push(
        <Text
          key={`lnk-${key++}`}
          onPress={() => {
            if (docTarget) {
              setActiveDocId(docTarget)
            } else if (/^https?:\/\/|^mailto:/.test(href)) {
              void Linking.openURL(href)
            }
          }}
          className="font-medium text-tomato underline"
        >
          {label}
        </Text>,
      )
      last = match.index + match[0].length
    }
    if (last < raw.length) {
      parts.push(cleanInlineMarkdown(raw.slice(last)))
    }
    return <Text className={baseClass}>{parts}</Text>
  }

  return (
    <View className="flex-1 bg-parchment">
      {/* Sticky doc search & picker */}
      <View className="border-b border-espresso/10 bg-linen px-4 pb-3 pt-3">
        <View className="flex-row items-center gap-2 rounded-xl border border-espresso/15 bg-sand/60 px-3 py-2">
          <IconSearch size={15} color="#706860" />
          <TextInput
            value={query}
            onChangeText={setQuery}
            placeholder="Search all 9 repository docs…"
            placeholderTextColor="#706860"
            className="flex-1 py-0 text-sm text-espresso"
          />
        </View>

        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerClassName="mt-2.5 flex-row gap-2">
          {matchingDocs.map((doc) => {
            const active = doc.id === currentDoc.id
            return (
              <Pressable
                key={doc.id}
                onPress={() => setActiveDocId(doc.id)}
                className={`rounded-full border px-3 py-1.5 ${
                  active ? 'border-basalt bg-basalt' : 'border-espresso/15 bg-sand'
                }`}
              >
                <Text className={`text-xs font-medium ${active ? 'text-ivory' : 'text-espresso'}`}>
                  {doc.title}
                </Text>
              </Pressable>
            )
          })}
        </ScrollView>
      </View>

      {/* Doc body */}
      <ScrollView className="flex-1" contentContainerClassName="p-4 pb-10">
        <View className="rounded-2xl border border-espresso/12 bg-linen p-4">
          <View className="flex-row flex-wrap items-center justify-between gap-2 border-b border-espresso/10 pb-3">
            <View className="flex-1">
              <Text className="text-[11px] font-semibold uppercase tracking-wide text-mineral">
                {currentDoc.group} · {currentDoc.sourcePath}
              </Text>
              <Text className="mt-0.5 text-lg font-semibold text-espresso">{currentDoc.title}</Text>
            </View>
            <View className="flex-row gap-2">
              <Pressable
                onPress={() => void Linking.openURL(`${REPO_BLOB_BASE}/${currentDoc.sourcePath}`)}
                className="flex-row items-center gap-1 rounded-lg border border-espresso/15 bg-sand px-2.5 py-1.5"
              >
                <Text className="text-[11px] font-semibold text-espresso">GitHub</Text>
                <IconExternal size={11} color="#171412" />
              </Pressable>
              <Pressable
                onPress={() => void Linking.openURL(`${API_BASE_URL}/docs/`)}
                className="flex-row items-center gap-1 rounded-lg bg-basalt px-2.5 py-1.5"
              >
                <Text className="text-[11px] font-semibold text-ivory">Swagger</Text>
              </Pressable>
            </View>
          </View>

          <View className="mt-4 gap-3">
            {blocks.map((block, idx) => {
              switch (block.kind) {
                case 'h1':
                  return (
                    <Text
                      key={idx}
                      className="mt-2 border-b border-espresso/10 pb-2 text-2xl font-semibold text-espresso"
                    >
                      {cleanInlineMarkdown(block.text)}
                    </Text>
                  )
                case 'h2':
                  return (
                    <Text
                      key={idx}
                      className="mt-4 border-b border-espresso/10 pb-1.5 text-lg font-semibold text-espresso"
                    >
                      {cleanInlineMarkdown(block.text)}
                    </Text>
                  )
                case 'h3':
                  return (
                    <Text key={idx} className="mt-2 text-base font-semibold text-espresso">
                      {cleanInlineMarkdown(block.text)}
                    </Text>
                  )
                case 'p':
                  return <View key={idx}>{renderRichText(block.text, 'text-sm leading-6 text-[#2f2a26]')}</View>
                case 'li':
                  return (
                    <View key={idx} className="flex-row gap-2 pl-2">
                      <Text className="text-sm font-bold text-tomato">{block.ordered ? '•' : '•'}</Text>
                      <View className="flex-1">
                        {renderRichText(block.text, 'text-sm leading-5 text-[#2f2a26]')}
                      </View>
                    </View>
                  )
                case 'quote':
                  return (
                    <View key={idx} className="rounded-r-xl border-l-4 border-saffron bg-sand/70 p-3">
                      <Text className="text-xs leading-5 text-espresso">
                        {cleanInlineMarkdown(block.text)}
                      </Text>
                    </View>
                  )
                case 'code':
                  return (
                    <View key={idx} className="overflow-hidden rounded-xl bg-basalt">
                      <View className="flex-row items-center justify-between border-b border-white/10 px-3 py-1.5">
                        <Text className="text-[10px] font-semibold uppercase text-ivory/50">
                          {block.lang || 'code'}
                        </Text>
                        <Pressable
                          onPress={() => void copyCode(block.code, idx)}
                          className="flex-row items-center gap-1 rounded bg-white/10 px-2 py-0.5"
                        >
                          <IconCopy size={11} color="#faf6ef" />
                          <Text className="text-[10px] font-medium text-ivory">
                            {copiedIdx === idx ? 'Copied' : 'Copy'}
                          </Text>
                        </Pressable>
                      </View>
                      <ScrollView horizontal className="p-3">
                        <Text className="font-mono text-[11px] leading-5 text-ivory">
                          {block.code}
                        </Text>
                      </ScrollView>
                    </View>
                  )
                case 'table':
                  return (
                    <ScrollView key={idx} horizontal className="rounded-xl border border-espresso/15">
                      <View>
                        {block.rows.map((row, rIdx) => (
                          <View
                            key={`r-${rIdx}`}
                            className={`flex-row border-b border-espresso/10 ${
                              rIdx === 0 ? 'bg-sand' : rIdx % 2 === 0 ? 'bg-sand/25' : 'bg-linen'
                            }`}
                          >
                            {row.map((cell, cIdx) => (
                              <Text
                                key={`c-${cIdx}`}
                                className={`w-36 px-2.5 py-2 text-[11px] ${
                                  rIdx === 0 ? 'font-semibold text-espresso' : 'text-mineral'
                                }`}
                              >
                                {cleanInlineMarkdown(cell)}
                              </Text>
                            ))}
                          </View>
                        ))}
                      </View>
                    </ScrollView>
                  )
                case 'hr':
                  return <View key={idx} className="my-2 border-t border-espresso/10" />
              }
            })}
          </View>
        </View>
      </ScrollView>
    </View>
  )
}
