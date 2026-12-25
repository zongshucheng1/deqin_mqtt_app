<script setup lang="ts">
import { computed } from "vue";
const props = withDefaults(
  defineProps<{ name: string; size?: number; color?: string }>(),
  { size: 23, color: "#91e6f3" },
);
// Warehouse and navigation glyphs mirror the approved APP artwork. Additional Lucide icons use assets/LUCIDE-LICENSE.
const paths: Record<string, string> = {
  "circle-help": '<circle cx="12" cy="12" r="10"/><path d="M8.85 9a3.24 3.24 0 0 1 6.35.8c0 2.33-3.2 2.47-3.2 4.25M12 17h.01"/>',
  close: '<path d="m6 6 12 12m0-12L6 18"/>',
  upgrade: '<circle cx="12" cy="12" r="9.3"/><path d="M12 16.6V7.4m-3.8 3.8L12 7.4l3.8 3.8"/>',
  copy: '<rect x="8" y="8" width="12.5" height="13" rx="2"/><path d="M15 5V4a1 1 0 0 0-1-1H5a2 2 0 0 0-2 2v10a1 1 0 0 0 1 1h1"/>',
  "arrow-left-right": '<path d="m16 3 4 4-4 4M20 7H4m4 14-4-4 4-4m-4 4h16"/>',
  "chevron-down": '<path d="m6 9 6 6 6-6"/>',
  "chevron-up": '<path d="m6 15 6-6 6 6"/>',
  "chevron-left": '<path d="m15 18-6-6 6-6"/>',
  "chevron-right": '<path d="m9 18 6-6-6-6"/>',
  filter: '<path d="M3 6h18M6 12h12m-9 6h6"/><circle cx="8" cy="6" r="2"/><circle cx="15" cy="12" r="2"/>',
  calendar:
    '<rect x="3" y="5" width="18" height="16" rx="2"/><path d="M16 3v4M8 3v4M3 11h18M8 15h2M14 15h2M8 18h2"/>',
  home: '<path d="m3 10 9-7 9 7v10h-6v-6H9v6H3z"/>',
  box: '<path d="m3 7 9-4 9 4-9 4-9-4Zm0 0v10l9 4 9-4V7m-9 4v10"/>',
  warehouse: '<path d="M3 20V9l6 3V8l6 3 1-7h3l2 16H3zM7 16h1m4 0h1m4 0h1"/>',
  scan: '<path d="M3 8V3h5m8 0h5v5m0 8v5h-5m-8 0H3v-5M3 12h18"/>',
  "qr-scan":
    '<path d="M3 7V4a1 1 0 0 1 1-1h3m10 0h3a1 1 0 0 1 1 1v3m0 10v3a1 1 0 0 1-1 1h-3m-10 0H4a1 1 0 0 1-1-1v-3"/><rect x="6" y="6" width="4" height="4" rx="0.5"/><rect x="14" y="6" width="4" height="4" rx="0.5"/><rect x="6" y="14" width="4" height="4" rx="0.5"/><path d="M14 14h4M14 17v1h1M18 17v1"/>',
  records:
    '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M8 8h8m-8 4h8m-8 4h5"/>',
  mine: '<circle cx="12" cy="8" r="3.5"/><path d="M5 20v-2q0-5 7-5t7 5v2"/>',
  users: '<circle cx="9" cy="8" r="3"/><path d="M3 19v-2c0-5 12-5 12 0v2m1-14a3 3 0 0 1 0 6m1 2q4 0 4 5"/>',
  truck: '<path d="M3 6h11v11H3zm11 4h4l3 4v3h-7"/><circle cx="6" cy="18" r="2"/><circle cx="17" cy="18" r="2"/>',
  RAW_WOOD:
    '<circle cx="7" cy="14" r="4"/><circle cx="7" cy="14" r="1"/><path d="m5 10 8-5q6-3 7 2 1 3-2 5l-8 5"/>',
  PEELING: '<path d="m3 7 9-4 9 4-9 4zm0 5 9 4 9-4M3 16l9 4 9-4"/>',
  DRYING: '<path d="M3 17h18v4H3zm3-3q-3-3 0-6m6 6q-3-3 0-8m6 8q-3-3 0-6"/>',
  WOOD_CORE:
    '<circle cx="7" cy="14" r="4"/><circle cx="7" cy="14" r="1"/><path d="m5 10 8-5q6-3 7 2 1 3-2 5l-8 5"/>',
  WHITE_BARK: '<path d="M5 18C4 7 11 4 20 4c-1 9-4 15-13 14M5 21l11-12"/>',
  print:
    '<path d="M7 8V3h10v5M7 18H4V9h16v9h-3M7 15h10v6H7z"/><path d="M16 12h1"/>',
  entry: '<path d="M12 3v12m-5-5 5 5 5-5M4 15v5h16v-5"/>',
  out: '<path d="M12 16V4m-5 5 5-5 5 5M4 15v5h16v-5"/>',
  shift: '<circle cx="12" cy="12" r="9"/><path d="M12 6v6l4 2"/>',
  shield: '<path d="m12 3 8 3v6q0 6-8 9-8-3-8-9V6z"/><path d="m8 12 3 3 5-6"/>',
  statistics: '<path d="M4 20h17M6 16v-5m5 5V4m5 12V8"/>',
};
const source = computed(
  () =>
    `data:image/svg+xml;charset=utf-8,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="${props.color}" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">${paths[props.name] || paths.records}</svg>`)}`,
);
</script>
<template>
  <image
    :src="source"
    :style="{ width: size + 'px', height: size + 'px', display: 'block' }"
    :aria-label="name"
  />
</template>
