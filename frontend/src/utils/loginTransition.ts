import { createProgram } from '@/utils/webgl'

/**
 * 登录转场：一层深色「墨迹」从登录按钮扩散盖满屏幕，此时切换页面，再从同一点溶开露出新页面。
 * 画布挂在 body 上，不随封面组件卸载。没有 WebGL 或系统要求减少动态效果时直接切换。
 */
const COVER_S = 0.26
const REVEAL_S = 0.34

const VERT = 'attribute vec2 aPos; void main(){ gl_Position = vec4(aPos, 0., 1.); }'
const FRAG = `
precision highp float;
uniform vec2 uOrigin; uniform float uReach, uCover, uReveal;
float hash(vec2 p){ vec3 q = fract(vec3(p.xyx) * .1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
float noise(vec2 p){
  vec2 i = floor(p), f = fract(p); f = f * f * (3. - 2. * f);
  return mix(mix(hash(i), hash(i + vec2(1., 0.)), f.x), mix(hash(i + vec2(0., 1.)), hash(i + vec2(1., 1.)), f.x), f.y);
}
void main(){
  vec2 p = gl_FragCoord.xy;
  float n = noise(p / 110.) * .65 + noise(p / 38.) * .35 - .5;
  float d = length(p - uOrigin) / uReach + n * .12;
  // 半径取 -.12 .. 1.12，保证两端分别是「完全没有」和「完全盖满」
  float a = uCover * 1.24 - .12, b = uReveal * 1.24 - .12;
  float body = smoothstep(a, a - .02, d) * smoothstep(b - .02, b, d);
  float glow = exp(-pow((d - a) * 95., 2.)) * step(uCover, .999) + exp(-pow((d - b) * 95., 2.)) * step(.001, uReveal);
  glow = min(1., glow) * .8;
  vec3 col = vec3(.02, .05, .085) * body * (1. - glow) + vec3(.2, .8, .92) * glow;
  gl_FragColor = vec4(col, max(body, glow));
}`

export async function loginTransition(from: HTMLElement | null, navigate: () => Promise<unknown>): Promise<void> {
  const layer = from && !window.matchMedia('(prefers-reduced-motion: reduce)').matches ? createLayer(from) : null
  if (!layer) {
    await navigate()
    return
  }
  try {
    await layer.run(COVER_S, (k) => layer.draw(k, 0))
    await navigate()
    // 等新页面画完第一帧再溶开，避免把挂载的卡顿算进动画
    await nextFrame()
    await nextFrame()
    await layer.run(REVEAL_S, (k) => layer.draw(1, k))
  } finally {
    layer.destroy()
  }
}

/** 后台标签页不触发 requestAnimationFrame，用定时器兜底，保证流程一定走完 */
function nextFrame(): Promise<void> {
  return new Promise((resolve) => {
    const done = () => {
      cancelAnimationFrame(raf)
      clearTimeout(timer)
      resolve()
    }
    const raf = requestAnimationFrame(done)
    const timer = setTimeout(done, 200)
  })
}

function createLayer(from: HTMLElement) {
  const canvas = document.createElement('canvas')
  const context = canvas.getContext('webgl', { alpha: true, antialias: false })
  if (!context) return null
  const gl: WebGLRenderingContext = context
  const program = createProgram(gl, VERT, FRAG)
  if (!program) return null

  const w = window.innerWidth
  const h = window.innerHeight
  // 边缘本来就是柔的，1 倍分辨率足够
  canvas.width = w
  canvas.height = h
  canvas.setAttribute('aria-hidden', 'true')
  canvas.style.cssText = 'position:fixed;inset:0;width:100%;height:100%;z-index:9999;pointer-events:none'

  const box = from.getBoundingClientRect()
  const ox = box.left + box.width / 2
  const oy = h - (box.top + box.height / 2)
  const reach = Math.hypot(Math.max(ox, w - ox), Math.max(oy, h - oy))

  gl.viewport(0, 0, w, h)
  gl.useProgram(program)
  gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer())
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
  const pos = gl.getAttribLocation(program, 'aPos')
  gl.enableVertexAttribArray(pos)
  gl.vertexAttribPointer(pos, 2, gl.FLOAT, false, 0, 0)
  const u = (n: string) => gl.getUniformLocation(program, n)
  gl.uniform2f(u('uOrigin'), ox, oy)
  gl.uniform1f(u('uReach'), reach)
  const uCover = u('uCover')
  const uReveal = u('uReveal')
  document.body.appendChild(canvas)

  return {
    draw(cover: number, reveal: number) {
      gl.uniform1f(uCover, cover)
      gl.uniform1f(uReveal, reveal)
      gl.drawArrays(gl.TRIANGLES, 0, 3)
    },
    async run(seconds: number, paint: (k: number) => void) {
      const t0 = performance.now()
      for (;;) {
        const t = Math.min(1, (performance.now() - t0) / 1000 / seconds)
        paint(t * t * (3 - 2 * t))
        if (t >= 1) return
        await nextFrame()
      }
    },
    destroy() {
      canvas.remove()
      gl.getExtension('WEBGL_lose_context')?.loseContext()
    },
  }
}
