<template>
  <div class="canvas-progress-container" ref="containerRef">
    <canvas ref="canvasRef"></canvas>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, watch } from 'vue'

const props = defineProps<{
  percentage: number
  status?: 'success' | 'warning' | 'exception' | 'active'
}>()

const containerRef = ref<HTMLElement | null>(null)
const canvasRef = ref<HTMLCanvasElement | null>(null)

let ctx: CanvasRenderingContext2D | null = null
let animationFrameId = 0
let resizeObserver: ResizeObserver | null = null
const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false

function needsContinuousFrame() {
  if (reducedMotion) return false
  const settling = Math.abs(state.targetProgress - state.currentProgress) > 0.08
  const active = props.status !== 'success' && props.status !== 'warning' && props.status !== 'exception' && state.currentProgress > 0 && state.currentProgress < 100
  return settling || active
}

function scheduleDraw() {
  if (animationFrameId) return
  animationFrameId = requestAnimationFrame(() => {
    animationFrameId = 0
    draw()
  })
}

// Animation state
const state = {
  currentProgress: 0, // Used for interpolation
  targetProgress: props.percentage || 0,
  width: 0,
  height: 24,         // Default height
  glowPhase: 0        // Used for pulsing head
}

// Configuration colors based on status
const getColors = () => {
  if (props.status === 'success') {
    return { bg: '#d1fae5', fill: '#10b981', glow: 'rgba(16, 185, 129, 0.6)' } // Green
  }
  if (props.status === 'warning' || props.status === 'exception') {
    return { bg: '#ffedd5', fill: '#f59e0b', glow: 'rgba(245, 158, 11, 0.6)' } // Orange/Yellow
  }
  // Default Active (Blue)
  return { bg: '#e0f2fe', fill: '#3b82f6', glow: 'rgba(59, 130, 246, 0.6)' }
}

const initCanvas = () => {
  if (!canvasRef.value || !containerRef.value) return

  const canvas = canvasRef.value
  const container = containerRef.value
  ctx = canvas.getContext('2d')

  const rect = container.getBoundingClientRect()
  state.width = rect.width
  // state.height remains 24

  // High DPI adaptation
  const dpr = window.devicePixelRatio || 1
  canvas.width = state.width * dpr
  canvas.height = state.height * dpr
  canvas.style.width = `${state.width}px`
  canvas.style.height = `${state.height}px`

  if (ctx) {
    ctx.scale(dpr, dpr)
  }
}

const draw = () => {
  if (!ctx || !canvasRef.value) return

  // Interpolate current progress towards target
  // Lerp: current += (target - current) * factor
  const diff = state.targetProgress - state.currentProgress
  if (!reducedMotion && Math.abs(diff) > 0.08) {
    state.currentProgress += diff * 0.14
  } else {
    state.currentProgress = state.targetProgress
  }

  // Update glow phase
  state.glowPhase += 0.05

  // Clear canvas
  ctx.clearRect(0, 0, state.width, state.height)

  const colors = getColors()
  const cornerRadius = state.height / 2

  // 1. Draw Background Track
  ctx.fillStyle = colors.bg
  ctx.beginPath()
  ctx.roundRect(0, 0, state.width, state.height, cornerRadius)
  ctx.fill()

  // 2. Draw Progress Bar
  const progressWidth = Math.max((state.currentProgress / 100) * state.width, 0)

  if (progressWidth > 0) {
    // Create gradient for the fill
    const gradient = ctx.createLinearGradient(0, 0, progressWidth, 0)
    gradient.addColorStop(0, `${colors.fill}66`) // 40% opacity at start
    gradient.addColorStop(1, colors.fill)        // Solid color at end

    ctx.fillStyle = gradient
    ctx.beginPath()

    // Determine rounding based on whether the bar is almost full
    if (progressWidth < state.width - 2) {
      // Left side rounded, right side flat
      ctx.beginPath()
      ctx.moveTo(cornerRadius, 0)
      ctx.lineTo(progressWidth, 0)
      ctx.lineTo(progressWidth, state.height)
      ctx.lineTo(cornerRadius, state.height)
      ctx.arc(cornerRadius, cornerRadius, cornerRadius, Math.PI / 2, Math.PI * 1.5)
      ctx.fill()
    } else {
      // Fully rounded when approaching 100%
      ctx.roundRect(0, 0, progressWidth, state.height, cornerRadius)
      ctx.fill()
    }

    // 3. Draw Glow Head (Only if running/active and progress > 0)
    if (props.status !== 'success' && props.status !== 'warning' && props.status !== 'exception') {
      const headX = progressWidth
      const headY = state.height / 2
      const pulseRadius = 4 + Math.sin(state.glowPhase) * 2 // Pulses between 2 and 6

      ctx.save()
      ctx.shadowBlur = 10
      ctx.shadowColor = colors.glow
      ctx.fillStyle = '#ffffff'

      ctx.beginPath()
      ctx.arc(headX - pulseRadius - 2, headY, pulseRadius, 0, Math.PI * 2)
      ctx.fill()
      ctx.restore()

      // Slanted high-tech line at the edge
      ctx.strokeStyle = 'rgba(255, 255, 255, 0.8)'
      ctx.lineWidth = 2
      ctx.beginPath()
      ctx.moveTo(headX - 6, 4)
      ctx.lineTo(headX - 2, state.height - 4)
      ctx.stroke()
    }
  }

  // Draw percentage text inside the bar
  ctx.fillStyle = progressWidth > 40 ? '#ffffff' : '#64748b'
  ctx.font = 'bold 12px sans-serif'
  ctx.textAlign = 'right'
  ctx.textBaseline = 'middle'

  const displayPercent = Math.round(state.currentProgress)
  // Ensure text doesn't overflow or get hidden when width is tiny
  const textX = progressWidth > 40 ? progressWidth - 10 : progressWidth + 30
  if (progressWidth > 40 || progressWidth < 10) {
     ctx.fillText(`${displayPercent}%`, textX, state.height / 2)
  }

  if (needsContinuousFrame()) {
    scheduleDraw()
  }
}

// Watchers
watch(() => [props.percentage, props.status], ([newVal]) => {
  state.targetProgress = Number(newVal) || 0
  scheduleDraw()
})

// Lifecycle
onMounted(() => {
  initCanvas()
  draw()

  // Setup ResizeObserver for responsive width
  if (containerRef.value) {
    resizeObserver = new ResizeObserver(() => {
      initCanvas()
      scheduleDraw()
    })
    resizeObserver.observe(containerRef.value)
  }
})

onUnmounted(() => {
  if (animationFrameId) cancelAnimationFrame(animationFrameId)
  if (resizeObserver && containerRef.value) {
    resizeObserver.unobserve(containerRef.value)
    resizeObserver.disconnect()
  }
})
</script>

<style scoped>
.canvas-progress-container {
  width: 100%;
  position: relative;
  overflow: hidden;
  border-radius: 12px; /* matches height/2 */
}
canvas {
  display: block;
}
</style>
