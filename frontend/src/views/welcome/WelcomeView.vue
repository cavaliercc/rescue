<template>
  <div class="cover">
    <!-- 背景层：网格 + 青色光晕 -->
    <div class="cover-grid"></div>
    <div class="cover-glow"></div>

    <!-- 中心内容 -->
    <div class="cover-content">
      <div class="emblem">
        <span class="pulse"></span>
        <span class="pulse pulse-delay"></span>
        <img class="emblem-icon" src="/didisos-logo.png" alt="didisos" />
      </div>

      <h1 class="title">救援辅助管理系统</h1>
      <p class="subtitle">RESCUE ASSIST PLATFORM</p>

      <form class="login-box" @submit.prevent="onLogin">
        <input
          v-model="username"
          class="field"
          type="text"
          placeholder="用户名"
          autocomplete="username"
        />
        <input
          v-model="password"
          class="field"
          type="password"
          placeholder="密码"
          autocomplete="current-password"
          @keyup.enter="onLogin"
        />
        <button class="enter-btn" type="submit" :disabled="loading">
          <span v-if="loading">登录中…</span>
          <template v-else>进入系统 <span class="arrow">→</span></template>
        </button>
      </form>
    </div>

    <footer class="cover-footer">Rescue Assist Platform · v1.0</footer>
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
    // 错误信息由 axios 响应拦截器统一弹出（如“用户名或密码错误”）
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
    radial-gradient(1200px 600px at 50% -10%, #123a5e 0%, transparent 60%),
    linear-gradient(160deg, #0b1220 0%, #0f172a 45%, #0b2545 100%);
}

/* 低透明度网格 */
.cover-grid {
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(rgba(56, 189, 248, 0.06) 1px, transparent 1px),
    linear-gradient(90deg, rgba(56, 189, 248, 0.06) 1px, transparent 1px);
  background-size: 44px 44px;
  mask-image: radial-gradient(circle at 50% 40%, #000 0%, transparent 75%);
  -webkit-mask-image: radial-gradient(circle at 50% 40%, #000 0%, transparent 75%);
}

/* 青色光晕 */
.cover-glow {
  position: absolute;
  top: -10%;
  left: 50%;
  transform: translateX(-50%);
  width: 640px;
  height: 640px;
  background: radial-gradient(circle, rgba(34, 211, 238, 0.16) 0%, transparent 70%);
  filter: blur(8px);
  pointer-events: none;
}

.cover-content {
  position: relative;
  z-index: 1;
  text-align: center;
  padding: 0 24px;
}

/* 徽标 + 脉冲信标 */
.emblem {
  position: relative;
  width: 108px;
  height: 108px;
  margin: 0 auto 28px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.emblem-icon {
  position: relative;
  z-index: 2;
  width: 76px;
  height: 76px;
  object-fit: contain;
  filter: drop-shadow(0 0 16px rgba(249, 115, 22, 0.55));
}
.pulse {
  position: absolute;
  inset: 0;
  border-radius: 9999px;
  border: 2px solid rgba(34, 211, 238, 0.5);
  animation: ping 2.4s cubic-bezier(0, 0, 0.2, 1) infinite;
}
.pulse-delay {
  animation-delay: 1.2s;
}
@keyframes ping {
  0% {
    transform: scale(0.7);
    opacity: 0.8;
  }
  80%,
  100% {
    transform: scale(1.9);
    opacity: 0;
  }
}

.title {
  font-size: clamp(1.9rem, 5vw, 3.1rem);
  font-weight: 800;
  letter-spacing: 0.08em;
  color: #f1f5f9;
  text-shadow: 0 0 24px rgba(56, 189, 248, 0.35);
  margin-bottom: 12px;
}
.subtitle {
  font-size: clamp(0.7rem, 2vw, 0.95rem);
  font-weight: 500;
  letter-spacing: 0.42em;
  color: #7dd3fc;
  margin-bottom: 40px;
  padding-left: 0.42em; /* 补偿末尾字距，使其视觉居中 */
}

/* 登录表单 */
.login-box {
  display: flex;
  flex-direction: column;
  gap: 14px;
  width: 300px;
  max-width: 82vw;
  margin: 0 auto;
}
.field {
  width: 100%;
  padding: 12px 16px;
  font-size: 0.95rem;
  color: #e2e8f0;
  background: rgba(15, 23, 42, 0.55);
  border: 1px solid rgba(56, 189, 248, 0.25);
  border-radius: 10px;
  outline: none;
  transition: border-color 0.2s ease, box-shadow 0.2s ease, background 0.2s ease;
}
.field::placeholder {
  color: #64748b;
}
.field:focus {
  border-color: #22d3ee;
  background: rgba(15, 23, 42, 0.8);
  box-shadow: 0 0 0 3px rgba(34, 211, 238, 0.15);
}

.enter-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  margin-top: 6px;
  padding: 13px 42px;
  font-size: 1.02rem;
  font-weight: 600;
  color: #04121f;
  cursor: pointer;
  border: none;
  border-radius: 9999px;
  background: linear-gradient(135deg, #38bdf8 0%, #22d3ee 100%);
  box-shadow: 0 8px 28px rgba(34, 211, 238, 0.35);
  transition: transform 0.2s ease, box-shadow 0.2s ease, filter 0.2s ease;
}
.enter-btn:hover:not(:disabled) {
  transform: translateY(-3px);
  filter: brightness(1.08);
  box-shadow: 0 14px 36px rgba(34, 211, 238, 0.5);
}
.enter-btn:active:not(:disabled) {
  transform: translateY(-1px);
}
.enter-btn:disabled {
  opacity: 0.7;
  cursor: not-allowed;
}
.enter-btn .arrow {
  transition: transform 0.2s ease;
}
.enter-btn:hover:not(:disabled) .arrow {
  transform: translateX(4px);
}

.cover-footer {
  position: absolute;
  bottom: 22px;
  right: 26px;
  z-index: 1;
  font-size: 0.72rem;
  letter-spacing: 0.12em;
  color: rgba(148, 163, 184, 0.55);
}

@media (max-width: 480px) {
  .subtitle {
    letter-spacing: 0.28em;
    padding-left: 0.28em;
  }
  .cover-footer {
    right: 50%;
    transform: translateX(50%);
    text-align: center;
  }
}
</style>
