<script setup>
defineProps({ name: String, size: { type: Number, default: 18 } })
const paths = {
  logo: 'M2 7l10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5',
  add: 'M5 12h14M12 5v14',
  close: 'M6 6l12 12M18 6 6 18',
  search: 'M18.5 10.5a8 8 0 1 1-16 0 8 8 0 1 1 16 0M16 16l5 5',
  calendar: 'M5 5h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V7q0-2 2-2M3 10h18M8 3v4m8-4v4M8 14h2m4 0h2m-8 3h2',
  pin: 'M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0M15 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0',
  clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0M12 7v5l3 2',
  people: 'M15 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M3 21v-1a8 6 0 0 1 16 0v1M18 5a4 4 0 0 1 0 7m1 3q3 1 3 5',
  logout: 'M10 3H5Q3 3 3 5v14q0 2 2 2h5m-1-9h12m-5-5 5 5-5 5',
  reset: 'M3 10a9 9 0 1 1 2 8M3 4v6h6',
  left: 'm15 6-6 6 6 6',
  right: 'm9 6 6 6-6 6',
  link: 'm9 15 6-6m-5 0 4-4a4 4 0 1 1 6 6l-4 4m-2 0-4 4a4 4 0 1 1-6-6l4-4',
  file: 'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8zM14 2v6h6m-12 5h8m-8 4h5',
  paperclip: 'm20 11-8 8A6 6 0 0 1 3.5 10.5l8-8a4 4 0 1 1 5.7 5.7l-8 8a2 2 0 1 1-2.8-2.8L14 6',
  check: 'M4 12l5 5L20 6',
  trash: 'M3 6h18M9 6V3h6v3M5 6l1 14q0 1 1 1h10q1 0 1-1l1-14M10 10v7m4-7v7',
  arrow: 'M4 12h16m-6-6 6 6-6 6',
  filter: 'M3 5h18l-7 8v5l-4 2v-7z',
  screen: 'M2 4h20v13H2zM12 17v4M7 21h10',
  send: 'm3 10 18-7-7 18-3-8zM11 13 21 3'
}
</script>

<template>
  <svg :width="size" :height="size" viewBox="0 0 24 24" stroke="currentColor" fill="none"
       stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path :d="paths[name]" />
  </svg>
</template>
