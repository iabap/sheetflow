<script>
const paths = {
  sparkle: 'M10 3Q10 12 19 12Q10 12 10 21Q10 12 1 12Q10 12 10 3ZM19 1v7M15.5 4.5h7',
  trial: 'M6 4.9a1 1 0 0 1 1.5-.86l12 7.1a1 1 0 0 1 0 1.72l-12 7.1A1 1 0 0 1 6 19.1Z',
  save: 'M5 3h11l5 5v11q0 2-2 2H5q-2 0-2-2V5q0-2 2-2ZM8 3v6h7V3M7 21v-8h10v8',
  settings: 'M3 7h3m5 0h10M3 17h10m5 0h3M6 7a2.5 2.5 0 1 0 5 0 2.5 2.5 0 1 0-5 0M13 17a2.5 2.5 0 1 0 5 0 2.5 2.5 0 1 0-5 0',
  download: 'M12 3v12m-5-5 5 5 5-5M4 15v4a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-4',
  preview: 'M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12Zm7 0a3 3 0 1 0 6 0 3 3 0 1 0-6 0',
  graph: 'M9 3h6v5H9zM3 16h6v5H3zm12 0h6v5h-6zM12 8v4m-6 4v-4h12v4',
  sources: 'M5 4h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V6q0-2 2-2ZM3 9h18M3 14.5h18M9 9v11',
  outputs: 'M14 21H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h8l5 5v3M14 3v6h5m-9 7h12m-4-4 4 4-4 4',
  edit: 'm15 5 4 4M4 16 17 3a1.4 1.4 0 0 1 2 0l2 2a1.4 1.4 0 0 1 0 2L8 20l-5 1Z'
}
</script>
<script setup>
defineProps({name:String})
</script>
<template>
  <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path :d="paths[name]"/>
  </svg>
</template>
