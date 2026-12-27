import DOMPurify from 'dompurify'
import { marked } from 'marked'
import { For, Show, createEffect, createMemo, createSignal } from 'solid-js'
import { API_BASE_URL } from '../lib/api'
import {
  DOCS,
  DOC_GROUPS,
  filterDocs,
  getDocById,
  resolveRelativeDocLink,
  type DocId,
} from '../lib/docsIndex'
import { activeDocId, navigateDoc } from '../lib/store'
import { IconExternal, IconSearch } from '../components/Icons'
import { StatusPill } from '../components/StatusPill'

marked.setOptions({
  gfm: true,
  breaks: false,
})

let mermaidInitialized = false

export function DocsView() {
  const [query, setQuery] = createSignal('')
  const [copiedMsg, setCopiedMsg] = createSignal<string | null>(null)
  let articleRef: HTMLDivElement | undefined

  const currentDoc = createMemo(() => getDocById(activeDocId()))
  const matchingDocs = createMemo(() => filterDocs(query()))

  const renderedHtml = createMemo(() => {
    const doc = currentDoc()
    const rawHtml = marked.parse(doc.content, { async: false }) as string
    const sanitized = DOMPurify.sanitize(rawHtml, {
      ADD_ATTR: ['target', 'rel', 'class', 'loading', 'decoding'],
    })
    return sanitized
  })

  // Render Mermaid diagrams lazily only when the active doc contains them, and attach copy buttons.
  createEffect(
    () => ({ id: currentDoc().id, html: renderedHtml() }),
    () => {
      const container = articleRef
      if (!container) return
      let cancelled = false

      // Rewrite relative ./docs/* image paths to same-origin BASE_URL with async lazy loading.
      const basePrefix = (import.meta.env.BASE_URL || '/').replace(/\/?$/, '/')
      const imgs = Array.from(container.querySelectorAll('img'))
      for (const img of imgs) {
        const rawSrc = img.getAttribute('src') ?? ''
        const docsMatch = rawSrc.match(/^(?:\.\/|\.\.\/)*docs\/(.+)$/)
        if (docsMatch) {
          img.src = `${basePrefix}docs/${docsMatch[1]}`
        }
        img.loading = 'lazy'
        img.decoding = 'async'
        img.classList.add('rounded-xl', 'border', 'border-line', 'bg-sand/40', 'max-w-full', 'h-auto', 'cursor-zoom-in')
        if (!img.dataset.boundZoom) {
          img.dataset.boundZoom = '1'
          img.addEventListener('click', () => {
            window.open(img.src, '_blank', 'noreferrer')
          })
        }
      }

      // Attach copy buttons to standard code blocks.
      const pres = Array.from(container.querySelectorAll('pre'))
      for (const pre of pres) {
        const code = pre.querySelector('code')
        if (!code) continue
        if (code.classList.contains('language-mermaid')) continue
        if (pre.querySelector('.doc-copy-btn')) continue

        pre.classList.add('relative', 'group')
        const btn = document.createElement('button')
        btn.type = 'button'
        btn.className = 'doc-copy-btn'
        btn.textContent = 'Copy'
        btn.addEventListener('click', async () => {
          try {
            await navigator.clipboard.writeText(code.textContent ?? '')
            btn.textContent = 'Copied'
            setCopiedMsg('Code snippet copied')
            window.setTimeout(() => {
              btn.textContent = 'Copy'
              setCopiedMsg(null)
            }, 1500)
          } catch {
            btn.textContent = 'Failed'
          }
        })
        pre.appendChild(btn)
      }

      // Lazy-load mermaid only when at least one diagram block is present.
      const mermaidBlocks = Array.from(container.querySelectorAll('code.language-mermaid'))
      if (mermaidBlocks.length === 0) return

      void (async () => {
        try {
          const mermaidMod = await import('mermaid')
          if (cancelled) return
          const mermaid = mermaidMod.default
          if (!mermaidInitialized) {
            mermaid.initialize({
              startOnLoad: false,
              securityLevel: 'strict',
              theme: 'base',
              themeVariables: {
                primaryColor: '#faf6ef',
                primaryTextColor: '#14110f',
                primaryBorderColor: '#c93824',
                lineColor: '#59524c',
                secondaryColor: '#ede7dc',
                tertiaryColor: '#e4efe9',
                fontFamily: '"Instrument Sans", system-ui, sans-serif',
              },
            })
            mermaidInitialized = true
          }

          for (let i = 0; i < mermaidBlocks.length; i++) {
            if (cancelled) return
            const codeEl = mermaidBlocks[i]
            const preEl = codeEl.parentElement
            if (!preEl) continue
            const def = codeEl.textContent ?? ''
            const wrapper = document.createElement('div')
            wrapper.className = 'doc-mermaid'
            try {
              const { svg } = await mermaid.render(`doc-mmd-${currentDoc().id}-${i}-${Date.now()}`, def)
              if (!cancelled) {
                wrapper.innerHTML = svg
                preEl.replaceWith(wrapper)
              }
            } catch {
              // Keep readable raw source if a diagram fails to parse.
            }
          }
        } catch {
          // Fallback keeps raw Mermaid source visible if dynamic chunk fails offline.
        }
      })()

      return () => {
        cancelled = true
      }
    },
  )

  function handleDocLinkClick(e: MouseEvent) {
    const target = e.target as HTMLElement | null
    const anchor = target?.closest('a')
    if (!anchor) return
    const href = anchor.getAttribute('href') ?? ''
    const resolved = resolveRelativeDocLink(href, currentDoc().sourcePath)
    if (resolved) {
      e.preventDefault()
      navigateDoc(resolved)
      window.scrollTo({ top: 0, behavior: 'smooth' })
      return
    }
    if (href.startsWith('http://') || href.startsWith('https://')) {
      anchor.setAttribute('target', '_blank')
      anchor.setAttribute('rel', 'noreferrer')
    } else if (!href.startsWith('#') && !href.startsWith('mailto:')) {
      // Rewrite remaining relative repo links (like source files) to GitHub blob URLs.
      e.preventDefault()
      const clean = href.replace(/^\.\//, '')
      window.open(`https://github.com/Push-IAO/project/blob/main/${clean}`, '_blank', 'noreferrer')
    }
  }

  function selectDoc(id: DocId) {
    navigateDoc(id)
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }

  return (
    <div class="space-y-6">
      {/* Header banner */}
      <div class="rounded-2xl bg-basalt p-6 text-ivory sm:p-8">
        <div class="flex flex-wrap items-end justify-between gap-4">
          <div class="max-w-2xl">
            <StatusPill tone="dark-saffron" dot>
              {DOCS.length} repository docs synced at build time
            </StatusPill>
            <h1 class="mt-3 text-3xl font-medium tracking-[-0.02em] text-ivory sm:text-4xl">
              Documentation Library
            </h1>
            <p class="mt-2 text-sm leading-relaxed text-ivory/75 sm:text-[15px]">
              Browse every engineering spec, architecture diagram, live benchmark report, API guide, and security policy directly inside the console.
            </p>
          </div>
          <div class="flex flex-wrap items-center gap-2.5">
            <a
              href={`${API_BASE_URL}/docs/`}
              target="_blank"
              rel="noreferrer"
              class="inline-flex items-center gap-1.5 rounded-lg border border-ivory/25 bg-ivory/10 px-4 py-2.5 text-sm font-medium text-ivory hover:bg-ivory/15"
            >
              Live Swagger UI <IconExternal />
            </a>
          </div>
        </div>
      </div>

      {/* Main Docs Layout */}
      <div class="grid grid-cols-1 gap-6 lg:grid-cols-[270px_minmax(0,1fr)]">
        {/* Sidebar (desktop) + compact picker (mobile) */}
        <aside class="min-w-0 space-y-4 lg:sticky lg:top-20 lg:self-start">
          <div class="surface-sheet p-4">
            <label for="docs-search" class="sr-only">
              Search documentation
            </label>
            <div class="relative">
              <IconSearch class="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-mineral-soft" />
              <input
                id="docs-search"
                type="search"
                value={query()}
                onInput={(e) => setQuery(e.currentTarget.value)}
                placeholder="Search docs…"
                class="w-full rounded-lg border border-line-strong bg-linen py-2 pl-9 pr-3 text-sm text-espresso placeholder:text-mineral-soft"
              />
            </div>

            {/* Mobile dropdown */}
            <label class="mt-3 block text-xs font-medium text-mineral lg:hidden">
              Select document
              <select
                value={currentDoc().id}
                onChange={(e) => selectDoc(e.currentTarget.value as DocId)}
                class="mt-1 w-full rounded-lg border border-line-strong bg-linen px-3 py-2 text-sm text-espresso"
              >
                <For each={matchingDocs()}>
                  {(d) => <option value={d.id}>{d.title}</option>}
                </For>
              </select>
            </label>

            {/* Desktop grouped nav */}
            <nav class="mt-4 hidden space-y-4 lg:block" aria-label="Documentation sections">
              <For each={DOC_GROUPS}>
                {(group) => {
                  const groupItems = () => matchingDocs().filter((d) => d.group === group)
                  return (
                    <Show when={groupItems().length > 0}>
                      <div>
                        <p class="mb-1.5 px-2 text-xs font-semibold text-mineral-soft">{group}</p>
                        <ul class="space-y-0.5">
                          <For each={groupItems()}>
                            {(doc) => {
                              const active = () => doc.id === currentDoc().id
                              return (
                                <li>
                                  <button
                                    type="button"
                                    onClick={() => selectDoc(doc.id)}
                                    class={`w-full rounded-lg px-2.5 py-2 text-left text-sm transition cursor-pointer ${
                                      active()
                                        ? 'bg-basalt font-medium text-ivory'
                                        : 'text-espresso hover:bg-sand'
                                    }`}
                                  >
                                    {doc.title}
                                  </button>
                                </li>
                              )
                            }}
                          </For>
                        </ul>
                      </div>
                    </Show>
                  )
                }}
              </For>
              <Show when={matchingDocs().length === 0}>
                <p class="px-2 text-xs text-mineral">No docs match “{query()}”.</p>
              </Show>
            </nav>
          </div>
        </aside>

        {/* Rendered Document Pane */}
        <article class="surface-sheet min-w-0 overflow-hidden">
          <div class="flex flex-wrap items-center justify-between gap-3 border-b border-line bg-sand/55 px-5 py-3.5 sm:px-7">
            <div class="min-w-0">
              <p class="text-xs text-mineral tabular-nums">
                {currentDoc().group} · <span class="font-medium text-espresso">{currentDoc().sourcePath}</span>
              </p>
              <p class="mt-0.5 text-xs text-mineral-soft">{currentDoc().summary}</p>
            </div>
            <div class="flex items-center gap-2">
              <Show when={copiedMsg()}>
                {(m) => <span class="text-xs font-medium text-sage">{m()}</span>}
              </Show>
              <a
                href={`https://github.com/Push-IAO/project/blob/main/${currentDoc().sourcePath}`}
                target="_blank"
                rel="noreferrer"
                class="inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-linen px-3 py-1.5 text-xs font-medium text-espresso hover:bg-sand"
              >
                Edit on GitHub <IconExternal />
              </a>
            </div>
          </div>

          <div
            ref={articleRef}
            class="doc-prose px-5 py-6 sm:px-8 sm:py-8"
            onClick={handleDocLinkClick}
            innerHTML={renderedHtml()}
          />
        </article>
      </div>
    </div>
  )
}
