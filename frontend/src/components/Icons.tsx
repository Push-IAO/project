interface IconProps {
  class?: string
}

export function BrandMark(props: IconProps) {
  return (
    <svg
      viewBox="0 0 28 28"
      fill="none"
      class={props.class ?? 'h-6 w-6'}
      aria-hidden="true"
    >
      <circle cx="14" cy="15.5" r="9.5" fill="currentColor" />
      <path
        d="M14 5.5c0-1.9 1.6-3.2 3.6-3.3-.2 2-1.7 3.3-3.6 3.3ZM14 5.5c-.2-1.6-1.5-2.7-3.1-2.7.2 1.6 1.4 2.7 3.1 2.7Z"
        fill="#26614c"
      />
      <circle cx="14" cy="15.5" r="3.1" fill="#f6f2ea" />
    </svg>
  )
}

export function IconMapPin(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <path d="M10 17.2s5.2-4.6 5.2-8.4a5.2 5.2 0 1 0-10.4 0c0 3.8 5.2 8.4 5.2 8.4Z" />
      <circle cx="10" cy="8.8" r="1.9" />
    </svg>
  )
}

export function IconClose(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <path d="m5.5 5.5 9 9m0-9-9 9" />
    </svg>
  )
}

export function IconMenu(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" class={props.class ?? 'h-5 w-5'} aria-hidden="true">
      <path d="M3.5 6h13M3.5 10h13M3.5 14h13" />
    </svg>
  )
}

export function IconCopy(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <rect x="7" y="7" width="9" height="9" rx="1.8" />
      <path d="M13 7V5.6A1.6 1.6 0 0 0 11.4 4H5.6A1.6 1.6 0 0 0 4 5.6v5.8A1.6 1.6 0 0 0 5.6 13H7" />
    </svg>
  )
}

export function IconRefresh(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <path d="M16 10a6 6 0 1 1-1.7-4.2" />
      <path d="M16.2 3.8v3.1h-3.1" />
    </svg>
  )
}

export function IconSend(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <path d="m17 3-7.4 7.4M17 3l-4.8 14-2.6-6.6L3 7.8 17 3Z" />
    </svg>
  )
}

export function IconExternal(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" class={props.class ?? 'h-3.5 w-3.5'} aria-hidden="true">
      <path d="M11 4h5v5M16 4l-7.5 7.5" />
      <path d="M15 11.5v2.8A1.7 1.7 0 0 1 13.3 16H5.7A1.7 1.7 0 0 1 4 14.3V6.7A1.7 1.7 0 0 1 5.7 5h2.8" />
    </svg>
  )
}

export function IconSearch(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <circle cx="8.8" cy="8.8" r="5.2" />
      <path d="m13 13 3.6 3.6" />
    </svg>
  )
}

export function IconArrowRight(props: IconProps) {
  return (
    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" class={props.class ?? 'h-4 w-4'} aria-hidden="true">
      <path d="M4.5 10h11M11 5.5 15.5 10 11 14.5" />
    </svg>
  )
}
