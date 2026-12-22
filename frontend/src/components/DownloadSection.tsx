import { Show, createSignal, onSettled } from 'solid-js'
import { IconArrowRight, IconExternal } from './Icons'
import { StatusPill } from './StatusPill'

const REPO_SLUG = 'Push-IAO/project'
const RELEASES_PAGE = `https://github.com/${REPO_SLUG}/releases`
const LATEST_RELEASE_API = `https://api.github.com/repos/${REPO_SLUG}/releases/latest`

const FALLBACK_ANDROID_APK = `https://github.com/${REPO_SLUG}/releases/latest/download/TomatoDispatch-android.apk`
const FALLBACK_IOS_SIM = `https://github.com/${REPO_SLUG}/releases/latest/download/TomatoDispatch-ios-simulator.app.zip`
const FALLBACK_IOS_IPA = `https://github.com/${REPO_SLUG}/releases/latest/download/TomatoDispatch-ios-unsigned.ipa`

interface LatestReleaseMeta {
  tagName: string
  publishedAt: string | null
  apkUrl: string
  apkSizeMb: string | null
  iosSimUrl: string
  iosIpaUrl: string
  releaseUrl: string
}

function formatBytesMb(bytes: unknown): string | null {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return null
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function formatDate(iso: string | null): string | null {
  if (!iso) return null
  try {
    return new Date(iso).toLocaleDateString(undefined, {
      year: 'numeric',
      month: 'short',
      day: 'numeric',
    })
  } catch {
    return null
  }
}

export function DownloadSection() {
  const [release, setRelease] = createSignal<LatestReleaseMeta | null>(null)
  const [loading, setLoading] = createSignal(true)

  onSettled(() => {
    const controller = new AbortController()
    void (async () => {
      try {
        const res = await fetch(LATEST_RELEASE_API, {
          headers: { Accept: 'application/vnd.github+json' },
          signal: controller.signal,
        })
        if (!res.ok) return
        const data = (await res.json()) as {
          tag_name?: string
          published_at?: string
          html_url?: string
          assets?: Array<{ name?: string; browser_download_url?: string; size?: number }>
        }
        const assets = data.assets ?? []
        const apk = assets.find((a) => a.name?.toLowerCase().endsWith('.apk'))
        const iosSim = assets.find((a) => a.name?.toLowerCase().includes('simulator'))
        const iosIpa = assets.find((a) => a.name?.toLowerCase().endsWith('.ipa'))

        if (data.tag_name) {
          setRelease({
            tagName: data.tag_name,
            publishedAt: data.published_at ?? null,
            apkUrl: apk?.browser_download_url ?? FALLBACK_ANDROID_APK,
            apkSizeMb: formatBytesMb(apk?.size),
            iosSimUrl: iosSim?.browser_download_url ?? FALLBACK_IOS_SIM,
            iosIpaUrl: iosIpa?.browser_download_url ?? FALLBACK_IOS_IPA,
            releaseUrl: data.html_url ?? RELEASES_PAGE,
          })
        }
      } catch {
        // Offline or rate-limited — fallback URLs stay ready.
      } finally {
        setLoading(false)
      }
    })()
    return () => controller.abort()
  })

  const apkHref = () => release()?.apkUrl ?? FALLBACK_ANDROID_APK
  const iosSimHref = () => release()?.iosSimUrl ?? FALLBACK_IOS_SIM
  const iosIpaHref = () => release()?.iosIpaUrl ?? FALLBACK_IOS_IPA
  const releasePageHref = () => release()?.releaseUrl ?? RELEASES_PAGE

  return (
    <section id="download" class="bg-ivory py-14 sm:py-20">
      <div class="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8">
        <div class="overflow-hidden rounded-2xl border border-white/10 bg-basalt text-ivory shadow-2xl shadow-black/20">
          <div class="grid grid-cols-1 gap-8 p-6 sm:p-10 lg:grid-cols-[minmax(0,1.25fr)_minmax(0,1fr)] lg:items-center">
            {/* Left column: headline + download CTAs */}
            <div>
              <div class="flex flex-wrap items-center gap-2.5">
                <StatusPill tone="dark-sage" dot>
                  <Show when={release()} fallback={loading() ? 'Checking latest build' : 'GitHub Releases'}>
                    {(r) => (
                      <span class="tabular-nums">
                        Latest {r().tagName}
                        {r().apkSizeMb ? ` · ${r().apkSizeMb}` : ''}
                      </span>
                    )}
                  </Show>
                </StatusPill>
                <span class="text-xs text-ivory/55 tabular-nums">
                  Expo · NativeWind · Android &amp; iOS
                </span>
              </div>

              <h2 class="mt-4 text-2xl font-medium tracking-[-0.025em] text-ivory sm:text-4xl sm:leading-[1.08]">
                Take the dispatch console
                <br />
                <span class="text-gold">right in your pocket.</span>
              </h2>

              <p class="mt-3 max-w-xl text-sm leading-relaxed text-ivory/72 sm:text-[15px]">
                A 1-to-1 native replica of this web console — nocturnal city map, live SSE order tracking, 5-second rider GPS pings, ops surge monitor, and full docs library. Android builds include built-in push notifications and one-tap in-app self-updates.
              </p>

              <div class="mt-6 flex flex-wrap items-center gap-3">
                <a
                  href={apkHref()}
                  target="_blank"
                  rel="noreferrer"
                  class="ts-button"
                >
                  Download Android APK
                  <IconArrowRight class="h-4 w-4" />
                </a>
                <a
                  href={iosIpaHref()}
                  target="_blank"
                  rel="noreferrer"
                  class="inline-flex min-h-[2.75rem] items-center justify-center gap-2 rounded-[0.65rem] border border-white/22 bg-white/8 px-4 py-2 text-sm font-medium text-ivory hover:bg-white/15"
                >
                  iOS Unsigned IPA
                </a>
                <a
                  href={iosSimHref()}
                  target="_blank"
                  rel="noreferrer"
                  class="inline-flex min-h-[2.75rem] items-center justify-center gap-1.5 rounded-[0.65rem] border border-white/16 bg-transparent px-3.5 py-2 text-xs font-medium text-ivory/80 hover:bg-white/10 hover:text-ivory"
                >
                  macOS Simulator .app
                </a>
              </div>

              <div class="mt-4 flex flex-wrap items-center gap-x-5 gap-y-1.5 text-xs text-ivory/60">
                <a
                  href={releasePageHref()}
                  target="_blank"
                  rel="noreferrer"
                  class="inline-flex items-center gap-1 text-ivory/80 underline underline-offset-2 hover:text-ivory"
                >
                  View all releases <IconExternal class="h-3 w-3" />
                </a>
                <Show when={release()?.publishedAt}>
                  {(dt) => <span class="tabular-nums">Published {formatDate(dt())}</span>}
                </Show>
                <span>Direct from GitHub Releases</span>
              </div>
            </div>

            {/* Right column: Android self-update flow card */}
            <div class="rounded-xl border border-white/12 bg-obsidian p-5 sm:p-6">
              <div class="flex items-center justify-between gap-2 border-b border-white/10 pb-3">
                <h3 class="text-sm font-semibold text-ivory">Seamless Android self-update</h3>
                <span class="rounded bg-gold/15 px-2 py-0.5 text-[11px] font-semibold text-gold">
                  In-App
                </span>
              </div>

              <ol class="mt-4 space-y-3.5 text-xs leading-relaxed text-ivory/75">
                <li class="flex gap-3">
                  <span class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-vermilion/20 text-[11px] font-semibold text-vermilion tabular-nums">
                    1
                  </span>
                  <div>
                    <p class="font-semibold text-ivory">Install once from this page</p>
                    <p class="mt-0.5 text-ivory/65">
                      Download <code class="text-gold">TomatoDispatch-android.apk</code> and allow installs from your browser when Android prompts.
                    </p>
                  </div>
                </li>
                <li class="flex gap-3">
                  <span class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-vermilion/20 text-[11px] font-semibold text-vermilion tabular-nums">
                    2
                  </span>
                  <div>
                    <p class="font-semibold text-ivory">Notification + in-app popup</p>
                    <p class="mt-0.5 text-ivory/65">
                      Every CI build publishes a new semantic release. Installed apps notify you and display release notes with an <strong class="text-ivory">Update Now</strong> dialog.
                    </p>
                  </div>
                </li>
                <li class="flex gap-3">
                  <span class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-mint/20 text-[11px] font-semibold text-mint tabular-nums">
                    3
                  </span>
                  <div>
                    <p class="font-semibold text-ivory">Download &amp; replace in place</p>
                    <p class="mt-0.5 text-ivory/65">
                      Streams the APK with live progress, verifies signing keys, and launches the Android package installer — keeping your saved session intact.
                    </p>
                  </div>
                </li>
              </ol>

              <p class="mt-4 border-t border-white/10 pt-3 text-[11px] text-ivory/55">
                iOS builds are unsigned for sideloading (AltStore / Sideloadly) or Xcode Simulator on macOS.
              </p>
            </div>
          </div>
        </div>
      </div>
    </section>
  )
}
