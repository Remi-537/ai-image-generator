<script setup lang="ts">
const paths = {
  grid: 'M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z',
  people: 'M16 20H3v-2a4 4 0 014-4h5a4 4 0 014 4z M13 7a3.5 3.5 0 11-7 0 3.5 3.5 0 017 0z M17 4a3.5 3.5 0 010 7 M21 20v-2a4 4 0 00-3-4',
  lock: 'M7 10V8a5 5 0 0110 0v2 M5 10h14v10H5z M12 14v2',
  logout: 'M12 4H5v16h7 M10 12h11m-4-4 4 4-4 4',
  back: 'm9 5-5 5 5 5 M4 10h10a5 5 0 010 10h-3',
  clock: 'M21 12a9 9 0 11-18 0 9 9 0 0118 0z M12 7v5l3 2',
  plus: 'M12 5v14M5 12h14',
  close: 'm6 6 12 12M18 6 6 18',
  replace: 'M4 8h16m-4-4 4 4-4 4m4 4H4m4-4-4 4 4 4',
  crop: 'M8 4v12h12 M4 8h12v12',
  panel: 'M3 5h18v14H3z M9 5v14 M5.5 9h1 M5.5 12h1',
  refresh: 'M20 8a8 8 0 10.5 7 M20 4v5h-5',
  copy: 'M8 8h12v12H8z M16 4H4v12',
  check: 'm5 12 4 4L19 6',
  attach: 'M8 13V6a3 3 0 016 0v10a2 2 0 01-4 0V8 M17 8v8a5 5 0 11-10 0v-2',
  mic: 'M9 6a3 3 0 016 0v6a3 3 0 01-6 0z M5 11v1a7 7 0 0014 0v-1 M12 19v3',
  search: 'M21 12a9 9 0 11-18 0 9 9 0 0118 0z M3 12h18 M12 3c4 5 4 13 0 18-4-5-4-13 0-18z',
  think: 'M9 18h6 M10 21h4 M8.5 15a6 6 0 117 0l-.5 1H9z',
  thinking: 'M12 10.8a1.2 1.2 0 100 2.4 1.2 1.2 0 000-2.4z M5 5c2-2 7 .4 11 4.4S22 18 20 20s-7-.4-11-4.4S3 7 5 5z M20 5c2 2-.4 7-4.4 11S7 22 5 20s.4-7 4.4-11S18 3 20 5z',
  magnifier: 'M16 10a6 6 0 11-12 0 6 6 0 0112 0z M15 15l5 5',
  document: 'M6 4h12v16H6z M9 8h6 M9 12h6 M9 16h4',
  link: 'M9 15l6-6 M7 16l-1 1a3 3 0 004 4l4-4a3 3 0 000-4 M17 8l1-1a3 3 0 00-4-4l-4 4a3 3 0 000 4',
  external: 'M7 17l10-10 M9 7h8v8',
  send: 'M12 19V5m-6 6 6-6 6 6',
  stop: 'M8 8h8v8H8z',
  speaker: 'M4 9h4l5-4v14l-5-4H4z M16 9a4 4 0 010 6 M18.5 6a8 8 0 010 12',
  down: 'M12 5v14m-6-6 6 6 6-6',
  chevron: 'm9 6 6 6-6 6',
  file: 'M6 3h8l4 4v14H6z M14 3v5h4 M9 13h6 M9 17h6',
  image: 'M4 4h16v16H4z M4 17l5-5 4 4 2-2 5 4 M15 9h.01',
  edit: 'M4 20h4L20 8l-4-4L4 16z M13 7l4 4',
  download: 'M12 4v12m-4-4 4 4 4-4M5 17v3h14v-3',
  settings: 'M4 7h16 M4 12h16 M4 17h16 M8 5v4 M15 10v4 M11 15v4',
}

defineProps<{ name: keyof typeof paths }>()
</script>

<template>
  <svg class="ui-icon" aria-hidden="true" viewBox="0 0 24 24" fill="none"
    stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round">
    <path :d="paths[name]" />
  </svg>
</template>
