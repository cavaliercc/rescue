<template>
  <div class="login-screen">
    <div class="login-panel rc-card">
      <div class="login-brand">
        <div class="login-mark">
          <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 2l7 4v5c0 5-3.5 8.5-7 9-3.5-.5-7-4-7-9V6l7-4z" />
            <path d="M12 8v4M10 10h4" />
          </svg>
        </div>
        <h1 class="login-h1">救援辅助系统</h1>
        <p class="login-p">请登录您的操作员账号</p>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="handleLogin">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="请输入用户名" size="large" prefix-icon="User" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            size="large"
            prefix-icon="Lock"
            show-password
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-button
          type="primary"
          size="large"
          class="w-full mt-2"
          :loading="loading"
          @click="handleLogin"
        >
          登录
        </el-button>
      </el-form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { login } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const authStore = useAuthStore()
const formRef = ref<FormInstance>()
const loading = ref(false)

const form = reactive({ username: '', password: '' })

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}

async function handleLogin() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    loading.value = true
    try {
      const res = await login(form)
      authStore.setAuth(res.data.token, res.data.username)
      router.push('/dashboard')
    } finally {
      loading.value = false
    }
  })
}
</script>

<style scoped>
.login-screen {
  min-height: 100vh;
  display: flex; align-items: center; justify-content: center;
  padding: 24px;
  background:
    radial-gradient(1000px 500px at 50% -10%, rgba(37, 99, 235, 0.14), transparent 60%),
    var(--rc-bg);
}
.login-panel { width: 100%; max-width: 400px; padding: 40px 36px; }
.login-brand { text-align: center; margin-bottom: 28px; }
.login-mark {
  width: 52px; height: 52px; margin: 0 auto 16px;
  display: grid; place-items: center; border-radius: 14px;
  color: #fff; background: linear-gradient(135deg, #2563eb, #1d4ed8);
  box-shadow: 0 8px 22px -8px rgba(37, 99, 235, 0.8);
}
.login-h1 { font-size: 1.5rem; font-weight: 800; color: var(--rc-text); }
.login-p { font-size: 0.85rem; color: var(--rc-text-3); margin-top: 6px; }
</style>
