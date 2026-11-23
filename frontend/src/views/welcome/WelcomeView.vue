<template>
  <div class="cover">
    <div class="cover-scan" aria-hidden="true"></div>
    <div class="cover-grid" aria-hidden="true"></div>
    <div class="cover-glow" aria-hidden="true"></div>
    <div class="cover-glow cover-glow--cyan" aria-hidden="true"></div>
    <div class="cover-glow cover-glow--red" aria-hidden="true"></div>

    <div class="cover-shell">
      <section class="cover-brand">
        <div class="brand-badge">
          <span class="rc-pulse"></span>
          OPS COMMAND · 救援指挥台
        </div>
        <div class="emblem">
          <span class="emblem-ring"></span>
          <span class="emblem-ring emblem-ring--2"></span>
          <img class="emblem-icon" src="/didisos-logo.png" alt="didisos" />
        </div>
        <h1 class="title">救援辅助<br />管理系统</h1>
        <p class="subtitle">RESCUE ASSIST PLATFORM</p>
        <ul class="cover-feats">
          <li><span class="feat-dot"></span> 实时接收 SOS 派单与调度</li>
          <li><span class="feat-dot"></span> 技师全流程签收 · 到达 · 完成</li>
          <li><span class="feat-dot"></span> GPS 轨迹模拟与多任务监控</li>
        </ul>
        <div class="cover-metrics">
          <div class="cover-metric">
            <span class="cover-metric-val rc-mono">24/7</span>
            <span class="cover-metric-lbl">值守</span>
          </div>
          <div class="cover-metric">
            <span class="cover-metric-val rc-mono">GPS</span>
            <span class="cover-metric-lbl">轨迹上报</span>
          </div>
          <div class="cover-metric">
            <span class="cover-metric-val rc-mono">SOS</span>
            <span class="cover-metric-lbl">平台对接</span>
          </div>
        </div>
      </section>

      <section class="cover-login">
        <form class="login-card rc-hud" @submit.prevent="onLogin">
          <div class="login-head">
            <span class="rc-eyebrow" style="color: #7dd3fc; -webkit-text-fill-color: #7dd3fc">OPERATOR ACCESS</span>
            <h2 class="login-title">操作员登录</h2>
            <p class="login-desc">输入账号以进入救援控制台</p>
          </div>

          <label class="field-wrap">
            <span class="field-label">用户名</span>
            <input
              v-model="username"
              class="field"
              type="text"
              placeholder="请输入用户名"
              autocomplete="username"
            />
          </label>
          <label class="field-wrap">
            <span class="field-label">密码</span>
            <input
              v-model="password"
              class="field"
              type="password"
              placeholder="请输入密码"
              autocomplete="current-password"
              @keyup.enter="onLogin"
            />
          </label>

          <button class="enter-btn" type="submit" :disabled="loading">
            <span v-if="loading">登录中…</span>
            <template v-else>进入系统 <span class="arrow">→</span></template>
          </button>
        </form>
      </section>
    </div>

    <footer class="cover-footer">Rescue Assist Platform · v1.0 · SECURE CHANNEL</footer>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const auth = useAuthStore()

const username = ref('')
const password = ref('')
const loading = ref(false)

async function onLogin() {
  if (!username.value || !password.value) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  loading.value = true
  try {
    const res = await login({ username: username.value, password: password.value })
    auth.setAuth(res.data.token, res.data.username)
    router.push('/dashboard')
  } catch {
    // 错误信息由 axios 响应拦截器统一弹出
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.cover {
  position: relative;
  min-height: 100vh;
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background:
    radial-gradient(1000px 520px at 18% 10%, rgba(37, 99, 235, 0.28) 0%, transparent 55%),
    radial-gradient(800px 480px at 88% 20%, rgba(34, 211, 238, 0.16) 0%, transparent 50%),
    radial-gradient(700px 420px at 70% 95%, rgba(220, 38, 38, 0.12) 0%, transparent 55%),
    linear-gradient(165deg, #05080f 0%, #0a1220 42%, #07101c 100%);
}

.cover-scan {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: repeating-linear-gradient(
    0deg,
    transparent,
    transparent 2px,
    rgba(34, 211, 238, 0.015) 2px,
    rgba(34, 211, 238, 0.015) 4px
  );
  opacity: 0.7;
  z-index: 0;
}

.cover-grid {
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(59, 130, 246, 0.08) 1px, transparent 1px),
    linear-gradient(90deg, rgba(59, 130, 246, 0.08) 1px, transparent 1px);
  background-size: 48px 48px;
  mask-image: radial-gradient(circle at 28% 42%, #000 0%, transparent 78%);
  -webkit-mask-image: radial-gradient(circle at 28% 42%, #000 0%, transparent 78%);
  perspective: 600px;
  transform: perspective(600px) rotateX(58deg) translateY(-8%) scale(1.35);
  transform-origin: center top;
  opacity: 0.55;
}

.cover-glow {
  position: absolute;
  top: -14%;
  left: 26%;
  transform: translateX(-50%);
  width: 620px;
  height: 620px;
  background: radial-gradient(circle, rgba(37, 99, 235, 0.28) 0%, transparent 70%);
  filter: blur(12px);
  pointer-events: none;
  animation: glow-breathe 8s ease-in-out infinite alternate;
}
.cover-glow--cyan {
  top: 8%;
  left: 78%;
  width: 420px;
  height: 420px;
  background: radial-gradient(circle, rgba(34, 211, 238, 0.2) 0%, transparent 70%);
  animation-delay: -3s;
}
.cover-glow--red {
  top: auto;
  bottom: -18%;
  left: 62%;
  width: 480px;
  height: 480px;
  background: radial-gradient(circle, rgba(220, 38, 38, 0.16) 0%, transparent 70%);
  animation-delay: -5s;
}
@keyframes glow-breathe {
  from { opacity: 0.7; transform: translateX(-50%) scale(1); }
  to { opacity: 1; transform: translateX(-50%) scale(1.08); }
}

.cover-shell {
  position: relative;
  z-index: 1;
  width: min(1120px, 92vw);
  display: grid;
  grid-template-columns: 1.15fr 0.85fr;
  gap: 56px;
  align-items: center;
  animation: shell-in 0.7s cubic-bezier(0.16, 1, 0.3, 1) both;
}
@keyframes shell-in {
  from { opacity: 0; transform: translateY(18px); }
  to { opacity: 1; transform: none; }
}

.cover-brand { color: #e2e8f0; }
.brand-badge {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 6px 14px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #7dd3fc;
  background: rgba(37, 99, 235, 0.14);
  border: 1px solid rgba(59, 130, 246, 0.35);
  margin-bottom: 26px;
  box-shadow: 0 0 24px -8px rgba(34, 211, 238, 0.55);
}

.emblem {
  position: relative;
  width: 108px;
  height: 108px;
  margin: 0 0 24px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.emblem-ring {
  position: absolute;
  inset: 0;
  border-radius: 50%;
  border: 1px solid rgba(34, 211, 238, 0.35);
  box-shadow: 0 0 20px rgba(34, 211, 238, 0.15);
  animation: ring-spin 12s linear infinite;
}
.emblem-ring--2 {
  inset: 10px;
  border-color: rgba(59, 130, 246, 0.3);
  border-style: dashed;
  animation-direction: reverse;
  animation-duration: 18s;
}
@keyframes ring-spin {
  to { transform: rotate(360deg); }
}
.emblem-icon {
  position: relative;
  z-index: 2;
  width: 58px;
  height: 58px;
  object-fit: contain;
  filter: drop-shadow(0 0 18px rgba(249, 115, 22, 0.55));
}

.title {
  font-size: clamp(2.2rem, 4.6vw, 3.5rem);
  font-weight: 800;
  line-height: 1.08;
  letter-spacing: 0.03em;
  color: #f8fafc;
  text-shadow: 0 0 40px rgba(59, 130, 246, 0.35);
  margin-bottom: 14px;
}
.subtitle {
  font-size: clamp(0.7rem, 2vw, 0.88rem);
  font-weight: 600;
  letter-spacing: 0.42em;
  color: transparent;
  background: linear-gradient(90deg, #22d3ee, #60a5fa 50%, #818cf8);
  -webkit-background-clip: text;
  background-clip: text;
  margin-bottom: 28px;
}
.cover-feats {
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-bottom: 28px;
}
.cover-feats li {
  display: flex;
  align-items: center;
  gap: 11px;
  font-size: 14px;
  color: #94a3b8;
}
.feat-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22d3ee;
  box-shadow: 0 0 10px rgba(34, 211, 238, 0.9);
  flex: none;
}

.cover-metrics {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
.cover-metric {
  min-width: 88px;
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(12, 18, 32, 0.45);
  backdrop-filter: blur(10px);
}
.cover-metric-val {
  display: block;
  font-size: 16px;
  font-weight: 700;
  color: #e2e8f0;
  margin-bottom: 4px;
}
.cover-metric-lbl {
  font-size: 11px;
  color: #64748b;
  letter-spacing: 0.08em;
}

.cover-login { display: flex; justify-content: center; }
.login-card {
  width: 100%;
  max-width: 400px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 36px 32px;
  border-radius: 20px;
  background: rgba(12, 18, 32, 0.62);
  border: 1px solid rgba(34, 211, 238, 0.18);
  box-shadow:
    0 30px 80px -30px rgba(0, 0, 0, 0.85),
    0 0 0 1px rgba(255, 255, 255, 0.04),
    inset 0 1px 0 rgba(255, 255, 255, 0.06),
    0 0 48px -20px rgba(37, 99, 235, 0.45);
  backdrop-filter: blur(18px) saturate(1.25);
  -webkit-backdrop-filter: blur(18px) saturate(1.25);
}
.login-head { margin-bottom: 4px; }
.login-title {
  font-size: 1.55rem;
  font-weight: 800;
  color: #f1f5f9;
  margin: 8px 0 4px;
}
.login-desc { font-size: 0.82rem; color: #64748b; }

.field-wrap { display: flex; flex-direction: column; gap: 6px; }
.field-label { font-size: 12px; font-weight: 600; color: #94a3b8; }
.field {
  width: 100%;
  padding: 12px 14px;
  font-size: 0.92rem;
  color: #e2e8f0;
  background: rgba(5, 8, 15, 0.65);
  border: 1px solid rgba(59, 130, 246, 0.22);
  border-radius: 11px;
  outline: none;
  transition: border-color 0.2s, box-shadow 0.2s, background 0.2s;
}
.field::placeholder { color: #4b5a72; }
.field:focus {
  border-color: #22d3ee;
  background: rgba(5, 8, 15, 0.9);
  box-shadow: 0 0 0 3px rgba(34, 211, 238, 0.18), 0 0 24px -8px rgba(34, 211, 238, 0.45);
}

.enter-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  margin-top: 8px;
  padding: 13px 24px;
  font-size: 1rem;
  font-weight: 700;
  color: #ffffff;
  cursor: pointer;
  border: none;
  border-radius: 12px;
  background: linear-gradient(135deg, #1d4ed8 0%, #2563eb 45%, #0891b2 100%);
  box-shadow: 0 12px 32px -10px rgba(37, 99, 235, 0.85), 0 0 0 1px rgba(255, 255, 255, 0.08) inset;
  transition: transform 0.2s cubic-bezier(0.16, 1, 0.3, 1), box-shadow 0.2s, filter 0.2s;
}
.enter-btn:hover:not(:disabled) {
  transform: translateY(-2px) scale(1.01);
  filter: brightness(1.08);
  box-shadow: 0 18px 42px -10px rgba(37, 99, 235, 0.95), 0 0 28px -8px rgba(34, 211, 238, 0.55);
}
.enter-btn:active:not(:disabled) { transform: translateY(0) scale(0.98); }
.enter-btn:disabled { opacity: 0.7; cursor: not-allowed; }
.enter-btn .arrow { transition: transform 0.2s; }
.enter-btn:hover:not(:disabled) .arrow { transform: translateX(4px); }

.cover-footer {
  position: absolute;
  bottom: 22px;
  right: 26px;
  z-index: 1;
  font-size: 0.72rem;
  letter-spacing: 0.14em;
  color: rgba(148, 163, 184, 0.45);
  font-family: var(--rc-mono, ui-monospace, monospace);
}

@media (max-width: 860px) {
  .cover {
    min-height: 100dvh;
    overflow-x: hidden;
    overflow-y: auto;
    flex-direction: column;
    align-items: center;
    justify-content: flex-start;
    padding: calc(28px + env(safe-area-inset-top)) 0 calc(28px + env(safe-area-inset-bottom));
  }
  .cover-shell {
    grid-template-columns: 1fr;
    gap: 32px;
    text-align: center;
    width: min(420px, 92vw);
  }
  .cover-brand { display: flex; flex-direction: column; align-items: center; }
  .subtitle { letter-spacing: 0.16em; }
  .brand-badge { max-width: 100%; white-space: normal; text-align: left; }
  .cover-feats { align-items: flex-start; }
  .cover-metrics { justify-content: center; }
  .login-card { padding: 24px 18px; }
  .field { font-size: 16px; }
  .cover-footer {
    position: static;
    transform: none;
    margin-top: 18px;
    text-align: center;
  }
}

@media (prefers-reduced-motion: reduce) {
  .cover-glow,
  .emblem-ring,
  .cover-shell { animation: none; }
}
</style>
