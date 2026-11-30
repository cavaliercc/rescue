<template>
  <div ref="mapEl" class="w-full h-full min-h-[400px] rounded-md overflow-hidden">
    <div v-if="loadError" class="flex items-center justify-center h-full bg-gray-100 dark:bg-slate-800 text-gray-500 dark:text-gray-400 text-sm">
      {{ loadError }}
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, watch } from 'vue'
import { loadAmap } from '@/utils/amap'

interface LatLon {
  lon: string
  lat: string
  address?: string
}

const props = withDefaults(
  defineProps<{
    origin?: LatLon | null
    destination?: LatLon | null
    routePoints?: Array<{ lon: string; lat: string }>
    /** Last known GPS point from backend (fallback / idle snap) */
    currentPosition?: { lon: string; lat: string } | null
    /** Number of points already reported by the task (0 = not started reporting) */
    reportedCount?: number
    /** Seconds between consecutive point reports — drives uniform segment speed */
    intervalSeconds?: number
    /** When true, vehicle animates forward along route at uniform speed */
    moving?: boolean
  }>(),
  {
    origin: null,
    destination: null,
    routePoints: () => [],
    currentPosition: null,
    reportedCount: 0,
    intervalSeconds: 30,
    moving: false,
  },
)

const mapEl = ref<HTMLDivElement | null>(null)
const loadError = ref('')

let map: any = null
let originMarker: any = null
let destMarker: any = null
let currentMarker: any = null
let routePolyline: any = null
let passedPolyline: any = null
let milestoneMarkers: any[] = []

/** Float index along routePoints (0 = first point). */
let visualIndex = 0
let animRaf = 0
let lastFrameTs = 0
/** When true, animation is actively ticking. */
let animRunning = false

onMounted(async () => {
  try {
    await loadAmap()
    initMap()
  } catch (e) {
    loadError.value = (e as Error).message
  }
})

onUnmounted(() => {
  stopAnimation()
  map?.destroy()
  map = null
})

function initMap() {
  const AMap = window.AMap
  map = new AMap.Map(mapEl.value, {
    zoom: 11,
    center: [116.397428, 39.90923],
    mapStyle: 'amap://styles/normal',
  })
  refreshAll()
}

function refreshAll() {
  updateMarkers()
  updateRoute()
  syncVehicle()
}

// ── Geometry helpers ──────────────────────────────────────────────────────────

function parsePath(): Array<[number, number]> {
  return (props.routePoints || [])
    .map((p) => [parseFloat(p.lon), parseFloat(p.lat)] as [number, number])
    .filter(([lon, lat]) => Number.isFinite(lon) && Number.isFinite(lat))
}

/** Linear interpolate along discrete path; index can be fractional. */
function positionAt(path: Array<[number, number]>, index: number): [number, number] {
  if (path.length === 0) return [0, 0]
  if (path.length === 1) return path[0]
  const max = path.length - 1
  const i = Math.min(Math.max(index, 0), max)
  const i0 = Math.floor(i)
  if (i0 >= max) return path[max]
  const t = i - i0
  const a = path[i0]
  const b = path[i0 + 1]
  return [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]
}

function bearingDeg(from: [number, number], to: [number, number]): number {
  const dLon = ((to[0] - from[0]) * Math.PI) / 180
  const lat1 = (from[1] * Math.PI) / 180
  const lat2 = (to[1] * Math.PI) / 180
  const y = Math.sin(dLon) * Math.cos(lat2)
  const x = Math.cos(lat1) * Math.sin(lat2) - Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLon)
  // AMap marker angle: 0 = north, clockwise
  return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360
}

// 方向指示标：SVG 箭头天然朝上（=正北/0°），rotate(方位角) 即为正确朝向，无 emoji 朝向歧义
function carHtml(angle = 0): string {
  return `<div class="current-marker" style="transform:rotate(${angle}deg)">` +
    `<svg class="nav-arrow" viewBox="0 0 24 24" width="26" height="26" aria-hidden="true">` +
    `<path d="M12 2 L20 21 L12 16 L4 21 Z"/></svg></div>`
}

// ── Markers / route ───────────────────────────────────────────────────────────

function updateMarkers() {
  if (!map || !window.AMap) return
  const AMap = window.AMap

  originMarker?.setMap(null)
  destMarker?.setMap(null)
  originMarker = null
  destMarker = null

  if (props.origin?.lon && props.origin?.lat) {
    originMarker = new AMap.Marker({
      position: [parseFloat(props.origin.lon), parseFloat(props.origin.lat)],
      title: props.origin.address || '起点',
      label: {
        content: `<div class="map-label origin-label">起</div>`,
        offset: new AMap.Pixel(0, -36),
      },
    })
    originMarker.setMap(map)
  }

  if (props.destination?.lon && props.destination?.lat) {
    destMarker = new AMap.Marker({
      position: [parseFloat(props.destination.lon), parseFloat(props.destination.lat)],
      title: props.destination.address || '终点',
      label: {
        content: `<div class="map-label dest-label">终</div>`,
        offset: new AMap.Pixel(0, -36),
      },
    })
    destMarker.setMap(map)
  }

  fitView()
}

function updateRoute() {
  if (!map || !window.AMap) return
  const AMap = window.AMap

  routePolyline?.setMap(null)
  routePolyline = null
  milestoneMarkers.forEach((m) => m?.setMap(null))
  milestoneMarkers = []

  const path = parsePath()
  if (path.length > 1) {
    routePolyline = new AMap.Polyline({
      path,
      strokeColor: '#3B82F6',
      strokeWeight: 5,
      strokeOpacity: 0.85,
      lineJoin: 'round',
      lineCap: 'round',
      zIndex: 50,
    })
    routePolyline.setMap(map)
    // 剪影原则：在轨迹上标出 25%（到达菱形）与 50%（施救圆形）触发里程碑
    if (path.length >= 6) {
      const specs = [
        { pct: 0.25, label: '25% 到达', cls: 'ms-arrive' },
        { pct: 0.5, label: '50% 开始', cls: 'ms-start' },
      ]
      for (const sp of specs) {
        const idx = Math.min(path.length - 2, Math.max(1, Math.round((path.length - 1) * sp.pct)))
        const m = new AMap.Marker({
          position: path[idx],
          anchor: 'center',
          zIndex: 120,
          title: sp.label,
          content: `<div class="map-milestone ${sp.cls}" title="${sp.label}"><span>${sp.label}</span></div>`,
        })
        m.setMap(map)
        milestoneMarkers.push(m)
      }
    }
    map.setFitView([routePolyline], false, [60, 60, 60, 60])
  }

  updatePassedTrail(path)
}

function updatePassedTrail(path: Array<[number, number]>) {
  if (!map || !window.AMap) return
  const AMap = window.AMap

  passedPolyline?.setMap(null)
  passedPolyline = null

  if (path.length < 2 || visualIndex <= 0) return

  const end = Math.min(Math.ceil(visualIndex) + 1, path.length)
  const full = path.slice(0, end)
  // Replace last point with exact visual position for a smooth trail tip
  const tip = positionAt(path, visualIndex)
  if (full.length >= 1) {
    const trail = full.slice(0, -1).concat([tip])
    if (trail.length < 2) return
    passedPolyline = new AMap.Polyline({
      path: trail,
      strokeColor: '#22c55e',
      strokeWeight: 5,
      strokeOpacity: 0.9,
      lineJoin: 'round',
      lineCap: 'round',
      zIndex: 60,
    })
    passedPolyline.setMap(map)
  }
}

// ── Vehicle animation ─────────────────────────────────────────────────────────

/**
 * Server has reported N points → physical vehicle is at index max(0, N-1).
 * After the first report, the car free-runs to the end at 1 segment / intervalSeconds
 * so motion stays continuous even when status is only polled every few seconds.
 * visualIndex is never allowed to lag behind the server (snap-forward on poll).
 */
function serverReachedIndex(): number {
  const n = props.reportedCount ?? 0
  return Math.max(0, n - 1)
}

function maxVisualIndex(pathLen: number): number {
  if (pathLen <= 0) return 0
  // Backend delays the first report by one interval — hold at start until then
  if ((props.reportedCount ?? 0) <= 0) return 0
  return pathLen - 1
}

function ensureMarker(pos: [number, number], angle = 0) {
  if (!map || !window.AMap) return
  const AMap = window.AMap

  if (!currentMarker) {
    currentMarker = new AMap.Marker({
      position: pos,
      offset: new AMap.Pixel(-14, -14),
      content: carHtml(angle),
      zIndex: 200,
      // Avoid default icon; content is the car emoji
      anchor: 'center',
    })
    currentMarker.setMap(map)
  } else {
    currentMarker.setPosition(pos)
    currentMarker.setContent(carHtml(angle))
  }
}

let lastAngle = 0

function placeMarkerAtIndex(path: Array<[number, number]>, index: number) {
  if (path.length === 0) return
  const pos = positionAt(path, index)
  const i0 = Math.min(Math.floor(index), path.length - 1)
  const i1 = Math.min(i0 + 1, path.length - 1)
  // 仅当前后两点确有位移时才更新朝向；重合点/终点/停顿时沿用上一次朝向，避免车头突然翻转
  if (i1 > i0) {
    const a = path[i0]
    const b = path[i1]
    if (a[0] !== b[0] || a[1] !== b[1]) {
      lastAngle = bearingDeg(a, b)
    }
  }
  ensureMarker(pos, lastAngle)
  updatePassedTrail(path)
}

function stopAnimation() {
  animRunning = false
  lastFrameTs = 0
  if (animRaf) {
    cancelAnimationFrame(animRaf)
    animRaf = 0
  }
}

function startAnimation() {
  if (animRunning) return
  animRunning = true
  lastFrameTs = 0
  animRaf = requestAnimationFrame(tick)
}

function tick(ts: number) {
  if (!animRunning) return

  const path = parsePath()
  if (path.length < 2 || !props.moving) {
    stopAnimation()
    return
  }

  if (!lastFrameTs) lastFrameTs = ts
  const dt = Math.min(0.1, (ts - lastFrameTs) / 1000) // seconds, cap for tab-switch spikes
  lastFrameTs = ts

  const interval = Math.max(1, props.intervalSeconds || 30)
  // One discrete route point per report interval → uniform index rate
  const rate = 1 / interval

  const maxIdx = maxVisualIndex(path.length)
  // Catch up if server jumped ahead (poll lag)
  const minIdx = serverReachedIndex()
  if (visualIndex < minIdx) visualIndex = minIdx

  if (visualIndex < maxIdx) {
    visualIndex = Math.min(maxIdx, visualIndex + rate * dt)
  }

  placeMarkerAtIndex(path, visualIndex)

  // Keep car roughly in view without constantly resetting zoom
  if (currentMarker && map && Math.floor(ts / 2000) !== Math.floor((ts - dt * 1000) / 2000)) {
    try {
      const pos = currentMarker.getPosition()
      if (pos && !map.getBounds()?.contains(pos)) {
        map.panTo(pos)
      }
    } catch {
      /* ignore bounds API differences */
    }
  }

  animRaf = requestAnimationFrame(tick)
}

/**
 * Reconcile marker + animation with latest props.
 */
function syncVehicle() {
  if (!map || !window.AMap) return

  const path = parsePath()

  // Paused / stopped / idle
  if (!props.moving) {
    stopAnimation()

    // Keep fractional progress when pausing mid-segment
    if (path.length > 0 && (props.reportedCount ?? 0) > 0) {
      const minIdx = serverReachedIndex()
      if (visualIndex < minIdx) visualIndex = minIdx
      placeMarkerAtIndex(path, visualIndex)
      return
    }

    // Completed / stopped without reports — prefer last currentPosition
    if (props.currentPosition?.lon && props.currentPosition?.lat) {
      const pos: [number, number] = [
        parseFloat(props.currentPosition.lon),
        parseFloat(props.currentPosition.lat),
      ]
      ensureMarker(pos, 0)
      return
    }

    // Fully idle: hide car
    if ((props.reportedCount ?? 0) <= 0) {
      currentMarker?.setMap(null)
      currentMarker = null
      passedPolyline?.setMap(null)
      passedPolyline = null
      visualIndex = 0
    }
    return
  }

  // Moving along route
  if (path.length === 0) {
    // Fall back to teleporting on currentPosition updates
    if (props.currentPosition?.lon) {
      const pos: [number, number] = [
        parseFloat(props.currentPosition.lon),
        parseFloat(props.currentPosition.lat),
      ]
      ensureMarker(pos, 0)
    }
    return
  }

  const minIdx = serverReachedIndex()
  if (visualIndex < minIdx) visualIndex = minIdx
  // Fresh start
  if ((props.reportedCount ?? 0) <= 0 && visualIndex === 0) {
    placeMarkerAtIndex(path, 0)
  } else {
    placeMarkerAtIndex(path, visualIndex)
  }

  startAnimation()
}

function fitView() {
  if (!map) return
  if (routePolyline) return // route already fitted
  const markers = [originMarker, destMarker].filter(Boolean)
  if (markers.length === 2) {
    map.setFitView(markers, false, [80, 80, 80, 80])
  } else if (markers.length === 1) {
    const m = markers[0]
    map.setCenter(m.getPosition())
    map.setZoom(14)
  }
}

// ── Watchers ──────────────────────────────────────────────────────────────────

watch(() => [props.origin, props.destination], updateMarkers, { deep: true })
watch(
  () => props.routePoints,
  () => {
    visualIndex = 0
    updateRoute()
    syncVehicle()
  },
  { deep: true },
)
watch(
  () => [props.moving, props.reportedCount, props.intervalSeconds, props.currentPosition],
  () => syncVehicle(),
  { deep: true },
)
</script>

<style>
.map-label {
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: bold;
  color: #fff;
  white-space: nowrap;
}
.origin-label { background: #22c55e; }
.dest-label { background: #ef4444; }
.map-milestone {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  color: #fff;
  white-space: nowrap;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.32);
  border: 1.5px solid rgba(255, 255, 255, 0.85);
}
.map-milestone::before {
  content: '';
  width: 6px;
  height: 6px;
  background: #fff;
  display: inline-block;
}
.ms-arrive { background: #0891b2; }
.ms-arrive::before { transform: rotate(45deg); border-radius: 1px; }
.ms-start { background: #7c3aed; }
.ms-start::before { border-radius: 50%; }
.current-marker {
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  transform-origin: 50% 50%;
  will-change: transform;
  filter: drop-shadow(0 1px 2px rgba(0, 0, 0, 0.35));
}
.nav-arrow {
  display: block;
  fill: #3b82f6;
  stroke: #ffffff;
  stroke-width: 1.4;
  stroke-linejoin: round;
}
</style>
