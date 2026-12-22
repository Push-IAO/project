import type { JSX } from '@solidjs/web'

export type PillTone = 'neutral' | 'sage' | 'saffron' | 'tomato'

interface StatusPillProps {
  tone?: PillTone
  dot?: boolean
  children: JSX.Element
  class?: string
}

const TONE_CLASSES: Record<PillTone, string> = {
  neutral: 'bg-sand text-mineral border-line',
  sage: 'bg-sage-soft text-sage border-sage/25',
  saffron: 'bg-saffron-soft text-saffron border-saffron/30',
  tomato: 'bg-tomato-soft text-tomato border-tomato/25',
}

const DOT_CLASSES: Record<PillTone, string> = {
  neutral: 'bg-mineral-soft',
  sage: 'bg-sage',
  saffron: 'bg-saffron',
  tomato: 'bg-tomato',
}

export function StatusPill(props: StatusPillProps) {
  const tone = () => props.tone ?? 'neutral'
  return (
    <span
      class={`inline-flex max-w-full items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium leading-snug ${TONE_CLASSES[tone()]} ${props.class ?? ''}`}
    >
      {props.dot && <span class={`h-1.5 w-1.5 shrink-0 rounded-full ${DOT_CLASSES[tone()]}`} />}
      {props.children}
    </span>
  )
}
