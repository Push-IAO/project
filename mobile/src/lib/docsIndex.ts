import AsyncStorage from '@react-native-async-storage/async-storage'
import { DOCS_BUNDLE } from '../generated-docs/docsBundle'

const RAW_REPO_BASE = 'https://raw.githubusercontent.com/Push-IAO/project/main'
const DOC_CACHE_PREFIX = 'tomato:doc:v1:'

export type DocSource = 'live' | 'cached' | 'bundled'

export type DocId =
  | 'overview'
  | 'architecture'
  | 'decisions'
  | 'metrics'
  | 'backend-api'
  | 'keepalive-worker'
  | 'contributing'
  | 'security'
  | 'code-of-conduct'

export interface DocEntry {
  id: DocId
  title: string
  group: 'Start Here' | 'Engineering' | 'Services' | 'Community'
  sourcePath: string
  summary: string
  content: string
}

export const DOCS: DocEntry[] = [
  {
    id: 'overview',
    title: 'Project Overview',
    group: 'Start Here',
    sourcePath: 'README.md',
    summary: 'System summary, live links, repository layout, and mobile downloads.',
    content: DOCS_BUNDLE.overview ?? '',
  },
  {
    id: 'architecture',
    title: 'System Architecture',
    group: 'Engineering',
    sourcePath: 'ARCHITECTURE.md',
    summary: 'End-to-end diagrams, state machine, Redis registry, Lua scripts, and DB schema.',
    content: DOCS_BUNDLE.architecture ?? '',
  },
  {
    id: 'decisions',
    title: 'Backend Decisions',
    group: 'Engineering',
    sourcePath: 'BACKEND_DECISIONS.md',
    summary: 'Chronological log of all 23 backend issues, fixes, and unique design choices.',
    content: DOCS_BUNDLE.decisions ?? '',
  },
  {
    id: 'metrics',
    title: 'Live Metrics',
    group: 'Engineering',
    sourcePath: 'METRICS.md',
    summary: 'Verified 100/100–1,200/100 live Render ramp (7,800 orders, 0 errors), native footprint & tests.',
    content: DOCS_BUNDLE.metrics ?? '',
  },
  {
    id: 'backend-api',
    title: 'Backend API Reference',
    group: 'Services',
    sourcePath: 'backend/README.md',
    summary: 'Endpoints by tag, SSE protocol, webhook signing, env vars, and tests.',
    content: DOCS_BUNDLE['backend-api'] ?? '',
  },
  {
    id: 'keepalive-worker',
    title: 'Keep-Alive Worker',
    group: 'Services',
    sourcePath: 'keepalive-worker/README.md',
    summary: '10-minute Cloudflare Worker cron keeping Render awake safely on free tier.',
    content: DOCS_BUNDLE['keepalive-worker'] ?? '',
  },
  {
    id: 'contributing',
    title: 'Contributing Guide',
    group: 'Community',
    sourcePath: 'CONTRIBUTING.md',
    summary: 'Branching, build checks, tests, and pull request expectations.',
    content: DOCS_BUNDLE.contributing ?? '',
  },
  {
    id: 'security',
    title: 'Security Policy',
    group: 'Community',
    sourcePath: 'SECURITY.md',
    summary: 'Supported versions and private vulnerability reporting.',
    content: DOCS_BUNDLE.security ?? '',
  },
  {
    id: 'code-of-conduct',
    title: 'Code of Conduct',
    group: 'Community',
    sourcePath: 'CODE_OF_CONDUCT.md',
    summary: 'Contributor Covenant v2.1 standards and admin content reporting.',
    content: DOCS_BUNDLE['code-of-conduct'] ?? '',
  },
]

const FILE_TO_DOC_ID: Record<string, DocId> = {
  'README.md': 'overview',
  'ARCHITECTURE.md': 'architecture',
  'BACKEND_DECISIONS.md': 'decisions',
  'METRICS.md': 'metrics',
  'backend/README.md': 'backend-api',
  'keepalive-worker/README.md': 'keepalive-worker',
  'CONTRIBUTING.md': 'contributing',
  'SECURITY.md': 'security',
  'CODE_OF_CONDUCT.md': 'code-of-conduct',
}

export function getDocById(id: DocId): DocEntry {
  return DOCS.find((d) => d.id === id) ?? DOCS[0]
}

export function resolveRelativeDocLink(href: string, currentSourcePath: string): DocId | null {
  if (!href || /^https?:\/\/|^mailto:|^#/.test(href)) return null
  const clean = href.split('#')[0].replace(/^\.\//, '')
  if (FILE_TO_DOC_ID[clean]) return FILE_TO_DOC_ID[clean]
  if (clean.startsWith('../')) {
    const up = clean.replace(/^(\.\.\/)+/, '')
    if (FILE_TO_DOC_ID[up]) return FILE_TO_DOC_ID[up]
  }
  if (currentSourcePath.includes('/') && !clean.includes('/')) {
    const prefix = currentSourcePath.slice(0, currentSourcePath.lastIndexOf('/') + 1)
    if (FILE_TO_DOC_ID[prefix + clean]) return FILE_TO_DOC_ID[prefix + clean]
  }
  return null
}

function normalizeRelativePath(href: string, currentSourcePath: string): string {
  const cleanHref = href.split('#')[0].split('?')[0]
  const baseParts = currentSourcePath.includes('/')
    ? currentSourcePath.slice(0, currentSourcePath.lastIndexOf('/')).split('/').filter(Boolean)
    : []
  const relParts = cleanHref.split('/')
  const stack = cleanHref.startsWith('/') ? [] : [...baseParts]
  for (const part of relParts) {
    if (!part || part === '.') continue
    if (part === '..') stack.pop()
    else stack.push(part)
  }
  return stack.join('/')
}

export function resolveRepoRawUrl(href: string, currentSourcePath: string): string {
  if (/^https?:\/\//i.test(href)) return href
  const norm = normalizeRelativePath(href, currentSourcePath)
  return `${RAW_REPO_BASE}/${norm}`
}

export async function loadCachedDoc(docId: DocId): Promise<string | null> {
  try {
    return await AsyncStorage.getItem(`${DOC_CACHE_PREFIX}${docId}`)
  } catch {
    return null
  }
}

export async function fetchLiveDoc(doc: DocEntry): Promise<{ content: string; source: DocSource }> {
  try {
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), 8000)
    const res = await fetch(`${RAW_REPO_BASE}/${doc.sourcePath}?t=${Date.now()}`, {
      signal: controller.signal,
      headers: { Accept: 'text/plain, text/markdown' },
    })
    clearTimeout(timer)
    if (res.ok) {
      const text = await res.text()
      if (text && text.trim().length > 0) {
        try {
          await AsyncStorage.setItem(`${DOC_CACHE_PREFIX}${doc.id}`, text)
        } catch {
          // Ignore storage quota errors cleanly.
        }
        return { content: text, source: 'live' }
      }
    }
  } catch {
    // Offline or timeout — fall back cleanly to cached or bundled doc.
  }

  const cached = await loadCachedDoc(doc.id)
  if (cached) {
    return { content: cached, source: 'cached' }
  }
  return { content: doc.content, source: 'bundled' }
}

export function filterDocs(query: string): DocEntry[] {
  const q = query.trim().toLowerCase()
  if (!q) return DOCS
  return DOCS.filter(
    (d) =>
      d.title.toLowerCase().includes(q) ||
      d.summary.toLowerCase().includes(q) ||
      d.sourcePath.toLowerCase().includes(q) ||
      d.content.toLowerCase().includes(q),
  )
}
