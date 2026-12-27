import overviewRaw from '../generated-docs/overview.md?raw'
import architectureRaw from '../generated-docs/architecture.md?raw'
import decisionsRaw from '../generated-docs/decisions.md?raw'
import metricsRaw from '../generated-docs/metrics.md?raw'
import backendApiRaw from '../generated-docs/backend-api.md?raw'
import keepaliveRaw from '../generated-docs/keepalive-worker.md?raw'
import contributingRaw from '../generated-docs/contributing.md?raw'
import securityRaw from '../generated-docs/security.md?raw'
import cocRaw from '../generated-docs/code-of-conduct.md?raw'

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
    summary: 'System summary, live links, repository layout, and quick highlights.',
    content: overviewRaw,
  },
  {
    id: 'architecture',
    title: 'System Architecture',
    group: 'Engineering',
    sourcePath: 'ARCHITECTURE.md',
    summary: 'End-to-end diagrams, state machine, Redis registry, Lua scripts, and DB schema.',
    content: architectureRaw,
  },
  {
    id: 'decisions',
    title: 'Backend Decisions & Fixes',
    group: 'Engineering',
    sourcePath: 'BACKEND_DECISIONS.md',
    summary: 'Chronological log of all 23 backend issues, fixes, and unique design choices.',
    content: decisionsRaw,
  },
  {
    id: 'metrics',
    title: 'Live Metrics & Benchmarks',
    group: 'Engineering',
    sourcePath: 'METRICS.md',
    summary: 'Verified 100/100–1,200/100 live Render ramp (7,800 orders, 0 errors), native footprint & tests.',
    content: metricsRaw,
  },
  {
    id: 'backend-api',
    title: 'Backend API Reference',
    group: 'Services',
    sourcePath: 'backend/README.md',
    summary: 'Endpoints by tag, SSE protocol, webhook signing, env vars, and tests.',
    content: backendApiRaw,
  },
  {
    id: 'keepalive-worker',
    title: 'Keep-Alive Worker',
    group: 'Services',
    sourcePath: 'keepalive-worker/README.md',
    summary: '10-minute Cloudflare Worker cron keeping Render awake safely on free tier.',
    content: keepaliveRaw,
  },
  {
    id: 'contributing',
    title: 'Contributing Guide',
    group: 'Community',
    sourcePath: 'CONTRIBUTING.md',
    summary: 'Branching, build checks, tests, and pull request expectations.',
    content: contributingRaw,
  },
  {
    id: 'security',
    title: 'Security Policy',
    group: 'Community',
    sourcePath: 'SECURITY.md',
    summary: 'Supported versions and private vulnerability reporting.',
    content: securityRaw,
  },
  {
    id: 'code-of-conduct',
    title: 'Code of Conduct',
    group: 'Community',
    sourcePath: 'CODE_OF_CONDUCT.md',
    summary: 'Contributor Covenant v2.1 standards and admin content reporting.',
    content: cocRaw,
  },
]

export const DOC_GROUPS: Array<DocEntry['group']> = [
  'Start Here',
  'Engineering',
  'Services',
  'Community',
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

export function getDocById(id: string | null | undefined): DocEntry {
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
