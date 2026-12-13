<template>
  <canvas v-show="ready" ref="canvasRef" class="net" aria-hidden="true"></canvas>
</template>

<script setup lang="ts">
/**
 * 封面背景「救援调度网络」：粒子勾出路网，车辆沿路线驶向救援点，到达时荡开一圈波纹。
 * 原生 WebGL，无第三方依赖。拿不到 WebGL 时不显示，露出封面自己的静态渐变；
 * 系统要求减少动态效果时只画一帧。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { Fleet, RoadNet, TILT, TRAIL_POINTS, project, type Pt } from '@/utils/rescueNet'
import { createProgram } from '@/utils/webgl'

const props = defineProps<{
  /** 救援点要避开的元素（文字、登录卡片） */
  avoid?: () => (HTMLElement | null | undefined)[]
}>()

const canvasRef = ref<HTMLCanvasElement | null>(null)
const ready = ref(false)

const RIPPLES = 4
const RIPPLE_S = 2.4

const PROJECT = `
uniform float uAspect, uPx;
vec4 toClip(vec2 p, out float w){ w = 1. + ${TILT.toFixed(2)} * p.y; return vec4(p.x / (uAspect * w), p.y / w, 0., 1.); }`

const DUST_VERT = `
${PROJECT}
uniform float uT;
uniform vec3 uRip[${RIPPLES}];
attribute vec4 aDust;
varying vec4 vC;
void main(){
  vec2 p = aDust.xy;
  float wave = 0.;
  for (int i = 0; i < ${RIPPLES}; i++) {
    float age = uRip[i].z;
    vec2 d = p - uRip[i].xy;
    float r = length(d);
    float x = r - age * .62;
    float g = exp(-x * x * 420.) * max(0., 1. - age) * step(0., age);
    p += d / max(r, .001) * g * .022;
    wave += g;
  }
  float w;
  gl_Position = toClip(p, w);
  float tw = .82 + .18 * sin(uT * (.6 + aDust.w) + aDust.w * 40.);
  float far = smoothstep(1.68, 1.05, w);
  gl_PointSize = uPx * (1.9 + aDust.z * 1.2 + wave * 2.2) / w;
  vec3 col = mix(vec3(.34, .56, .86), vec3(.45, .93, 1.), min(1., wave));
  vC = vec4(col, (aDust.z * tw + wave * .9) * far);
}`

const DUST_FRAG = `
precision mediump float;
varying vec4 vC;
void main(){
  float a = smoothstep(.5, .3, length(gl_PointCoord - .5)) * vC.a;
  gl_FragColor = vec4(vC.rgb * a, a);
}`

// aMark：x, y, 尺寸, 形状（0 柔光点 / 1 地面圆环）
const MARK_VERT = `
${PROJECT}
attribute vec4 aMark; attribute vec4 aColor;
varying vec4 vC; varying float vKind;
void main(){
  float w;
  gl_Position = toClip(aMark.xy, w);
  gl_PointSize = uPx * aMark.z / w;
  vC = aColor; vKind = aMark.w;
}`

const MARK_FRAG = `
precision mediump float;
varying vec4 vC; varying float vKind;
void main(){
  vec2 q = gl_PointCoord - .5;
  float a;
  if (vKind > .5) {
    q.y *= 1.7;
    float r = length(q);
    a = smoothstep(.07, .02, abs(r - .42));
  } else {
    float r = length(q) * 2.;
    a = pow(max(0., 1. - r), 2.2) + smoothstep(.3, .18, r);
  }
  a = min(1., a) * vC.a;
  gl_FragColor = vec4(vC.rgb * a, a);
}`

const CYAN = [0.4, 0.91, 0.98]
const AMBER = [0.98, 0.57, 0.24]

let cleanup: (() => void) | null = null

onMounted(() => {
  const canvas = canvasRef.value
  if (canvas) cleanup = start(canvas)
})
onBeforeUnmount(() => cleanup?.())

function start(canvas: HTMLCanvasElement): (() => void) | null {
  const context = canvas.getContext('webgl', { alpha: true, antialias: false, powerPreference: 'low-power' })
  if (!context) return null
  const gl: WebGLRenderingContext = context

  const dustProg = createProgram(gl, DUST_VERT, DUST_FRAG)
  const markProg = createProgram(gl, MARK_VERT, MARK_FRAG)
  if (!dustProg || !markProg) return null

  const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  const dustBuf = gl.createBuffer()
  const markBuf = gl.createBuffer()
  const u = (p: WebGLProgram, n: string) => gl.getUniformLocation(p, n)
  const dustU = { aspect: u(dustProg, 'uAspect'), px: u(dustProg, 'uPx'), t: u(dustProg, 'uT'), rip: u(dustProg, 'uRip') }
  const markU = { aspect: u(markProg, 'uAspect'), px: u(markProg, 'uPx') }
  const dustLoc = gl.getAttribLocation(dustProg, 'aDust')
  const markLoc = gl.getAttribLocation(markProg, 'aMark')
  const colorLoc = gl.getAttribLocation(markProg, 'aColor')

  gl.enable(gl.BLEND)
  gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA)

  let aspect = 1
  let px = 1
  let net: RoadNet
  let fleet: Fleet
  let marks = new Float32Array(0)
  let markCount = 0
  /** 每圈波纹：x, y, 已过时间占比（-1 = 空闲） */
  const ripples = new Float32Array(RIPPLES * 3)
  let nextRipple = 0
  let time = 0
  let last = 0
  let raf = 0

  function isOpen(p: Pt): boolean {
    const s = project(p, aspect)
    if (Math.abs(s.x) > 0.93 || s.y > 0.84 || s.y < -0.86) return false
    const x = ((s.x + 1) / 2) * canvas.clientWidth
    const y = ((1 - s.y) / 2) * canvas.clientHeight
    const pad = 24
    return !(props.avoid?.() ?? []).some((el) => {
      if (!el) return false
      const r = el.getBoundingClientRect()
      return x > r.left - pad && x < r.right + pad && y > r.top - pad && y < r.bottom + pad
    })
  }

  function build() {
    const small = canvas.clientWidth < 720
    const dpr = Math.min(window.devicePixelRatio || 1, small ? 1.5 : 2)
    canvas.width = Math.round(canvas.clientWidth * dpr)
    canvas.height = Math.round(canvas.clientHeight * dpr)
    gl.viewport(0, 0, canvas.width, canvas.height)
    aspect = canvas.width / Math.max(1, canvas.height)
    px = dpr
    ripples.fill(-1)
    net = new RoadNet(aspect, small ? 0.015 : 0.0095)
    fleet = new Fleet(net, small ? 2 : 5, isOpen, (p) => {
      ripples.set([p.x, p.y, 0], nextRipple * 3)
      nextRipple = (nextRipple + 1) % RIPPLES
    })
    gl.bindBuffer(gl.ARRAY_BUFFER, dustBuf)
    gl.bufferData(gl.ARRAY_BUFFER, net.dust, gl.STATIC_DRAW)
  }

  function mark(p: Pt, size: number, kind: number, color: number[], alpha: number) {
    const o = markCount * 8
    if (o + 8 > marks.length) {
      const bigger = new Float32Array(Math.max(4096, marks.length * 2))
      bigger.set(marks)
      marks = bigger
    }
    marks.set([p.x, p.y, size, kind, color[0], color[1], color[2], alpha], o)
    markCount++
  }

  function drawFleet() {
    markCount = 0
    for (const v of fleet.vehicles) {
      const end = v.path[v.path.length - 1]
      const head = Math.floor(v.head)
      const appear = v.phase === 'wait' ? Math.min(1, v.clock / 0.6) : 1
      if (v.phase !== 'rest') {
        // 待走的路线（橙色虚线）和救援点
        for (let i = head + 4; i < v.path.length; i += 3) mark(v.path[i], 4.2, 0, AMBER, 0.8 * appear)
        const beat = (time * 0.8) % 1
        mark(end, 22 + 44 * beat, 1, AMBER, (1 - beat) * appear)
        mark(end, 24, 0, AMBER, appear)
      }
      // 车尾拖光与车头；停稳后拖光收掉
      const fade = v.phase === 'drive' ? 1 : v.phase === 'rest' ? Math.max(0, 1 - v.clock / 0.8) : 0
      if (fade > 0) {
        for (let i = Math.max(0, head - TRAIL_POINTS); i < head; i++) {
          const k = 1 - (head - i) / TRAIL_POINTS
          mark(v.path[i], 3 + 5 * k, 0, CYAN, k * k * fade)
        }
      }
      const a = v.path[head]
      const b = v.path[Math.min(head + 1, v.path.length - 1)]
      const f = v.head - head
      mark({ x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f }, 30, 0, CYAN, 1)
    }
  }

  function draw() {
    gl.clearColor(0, 0, 0, 0)
    gl.clear(gl.COLOR_BUFFER_BIT)

    gl.useProgram(dustProg)
    gl.uniform1f(dustU.aspect, aspect)
    gl.uniform1f(dustU.px, px)
    gl.uniform1f(dustU.t, time)
    gl.uniform3fv(dustU.rip, ripples)
    gl.bindBuffer(gl.ARRAY_BUFFER, dustBuf)
    gl.enableVertexAttribArray(dustLoc)
    gl.vertexAttribPointer(dustLoc, 4, gl.FLOAT, false, 0, 0)
    gl.drawArrays(gl.POINTS, 0, net.dust.length / 4)

    drawFleet()
    gl.useProgram(markProg)
    gl.uniform1f(markU.aspect, aspect)
    gl.uniform1f(markU.px, px)
    gl.bindBuffer(gl.ARRAY_BUFFER, markBuf)
    gl.bufferData(gl.ARRAY_BUFFER, marks.subarray(0, markCount * 8), gl.DYNAMIC_DRAW)
    gl.enableVertexAttribArray(markLoc)
    gl.enableVertexAttribArray(colorLoc)
    gl.vertexAttribPointer(markLoc, 4, gl.FLOAT, false, 32, 0)
    gl.vertexAttribPointer(colorLoc, 4, gl.FLOAT, false, 32, 16)
    gl.drawArrays(gl.POINTS, 0, markCount)
  }

  function frame(now: number) {
    raf = requestAnimationFrame(frame)
    // 首帧的时间戳可能早于 play() 里取的 performance.now()，负数会让车辆倒退出路线起点
    const dt = Math.min(0.05, Math.max(0, now - last) / 1000)
    last = now
    time += dt
    for (let i = 0; i < RIPPLES; i++) {
      const k = i * 3 + 2
      if (ripples[k] >= 0) ripples[k] = ripples[k] + dt / RIPPLE_S > 1 ? -1 : ripples[k] + dt / RIPPLE_S
    }
    fleet.step(dt)
    draw()
  }

  function play() {
    cancelAnimationFrame(raf)
    raf = 0
    if (still || document.hidden) return
    last = performance.now()
    raf = requestAnimationFrame(frame)
  }

  let resizeTimer = 0
  let builtW = 0
  let builtH = 0
  function resize() {
    // 手机弹出键盘 / 收起地址栏只改高度，不值得重建整张路网
    const w = canvas.clientWidth
    const h = canvas.clientHeight
    if (!w || !h || (w === builtW && Math.abs(h - builtH) < builtH * 0.45)) return
    builtW = w
    builtH = h
    build()
    draw()
  }
  const observer = new ResizeObserver(() => {
    clearTimeout(resizeTimer)
    resizeTimer = window.setTimeout(resize, builtW ? 150 : 0)
  })

  function onLost(e: Event) {
    e.preventDefault()
    cancelAnimationFrame(raf)
    ready.value = false
  }

  // v-show 隐藏时画布没有尺寸，先显示再量
  ready.value = true
  canvas.style.display = ''
  resize()
  observer.observe(canvas)
  document.addEventListener('visibilitychange', play)
  canvas.addEventListener('webglcontextlost', onLost)
  play()

  return () => {
    cancelAnimationFrame(raf)
    clearTimeout(resizeTimer)
    observer.disconnect()
    document.removeEventListener('visibilitychange', play)
    canvas.removeEventListener('webglcontextlost', onLost)
    gl.getExtension('WEBGL_lose_context')?.loseContext()
  }
}
</script>

<style scoped>
.net {
  position: fixed;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
  animation: net-in 1.2s ease-out both;
}
@keyframes net-in {
  from { opacity: 0; }
}
@media (prefers-reduced-motion: reduce) {
  .net { animation: none; }
}
</style>
