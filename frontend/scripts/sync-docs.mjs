import { copyFileSync, cpSync, existsSync, mkdirSync, rmSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(__dirname, '..', '..')
const outDir = resolve(__dirname, '..', 'src', 'generated-docs')
const publicDocsDir = resolve(__dirname, '..', 'public', 'docs')

const DOCS = [
  ['README.md', 'overview.md'],
  ['ARCHITECTURE.md', 'architecture.md'],
  ['BACKEND_DECISIONS.md', 'decisions.md'],
  ['METRICS.md', 'metrics.md'],
  ['backend/README.md', 'backend-api.md'],
  ['keepalive-worker/README.md', 'keepalive-worker.md'],
  ['CONTRIBUTING.md', 'contributing.md'],
  ['SECURITY.md', 'security.md'],
  ['CODE_OF_CONDUCT.md', 'code-of-conduct.md'],
]

mkdirSync(outDir, { recursive: true })

let copied = 0
for (const [srcRel, destName] of DOCS) {
  const srcPath = resolve(repoRoot, srcRel)
  const destPath = resolve(outDir, destName)
  if (!existsSync(srcPath)) {
    throw new Error(`Missing documentation source: ${srcPath}`)
  }
  copyFileSync(srcPath, destPath)
  copied++
}

// Mirror docs/ assets (schema-er.svg, screenshots/*.png) so GitHub Pages serves them same-origin.
const repoDocsDir = resolve(repoRoot, 'docs')
if (existsSync(repoDocsDir)) {
  rmSync(publicDocsDir, { recursive: true, force: true })
  cpSync(repoDocsDir, publicDocsDir, { recursive: true })
  console.log('Synced docs/ assets to public/docs/')
}

console.log(`Synced ${copied} documentation files to src/generated-docs/`)
