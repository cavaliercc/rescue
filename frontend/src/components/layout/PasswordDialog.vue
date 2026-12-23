<template>
  <el-dialog
    :model-value="modelValue" title="修改登录密码" width="min(420px, 92vw)" append-to-body
    :close-on-click-modal="false" @update:model-value="emit('update:modelValue', $event)" @closed="reset"
  >
    <form id="password-form" class="pw-form" @submit.prevent="submit">
      <!-- 让浏览器的密码管理器知道改的是哪个账号 -->
      <input class="pw-user" type="text" autocomplete="username" :value="auth.username" readonly tabindex="-1" aria-hidden="true" />
      <label for="pw-old">当前密码</label>
      <el-input id="pw-old" v-model="oldPassword" type="password" show-password autocomplete="current-password" @input="error = ''" />
      <label for="pw-new">新密码</label>
      <el-input
        id="pw-new" v-model="newPassword" type="password" show-password autocomplete="new-password"
        placeholder="至少 8 位" @input="error = ''"
      />
      <label for="pw-again">再输一次新密码</label>
      <el-input id="pw-again" v-model="again" type="password" show-password autocomplete="new-password" @input="error = ''" />
      <p class="pw-error" role="alert">{{ error }}</p>
      <p class="pw-tip">改完后，其他设备和浏览器上的登录会失效，要用新密码重新登录；当前页面不受影响。</p>
    </form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" native-type="submit" form="password-form" :loading="saving">确认修改</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { changePassword } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { whileChangingToken } from '@/utils/session'

defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [open: boolean] }>()

const auth = useAuthStore()
const oldPassword = ref('')
const newPassword = ref('')
const again = ref('')
const error = ref('')
const saving = ref(false)

function reset() {
  oldPassword.value = newPassword.value = again.value = error.value = ''
}

async function submit() {
  if (saving.value) return
  if (!oldPassword.value) return void (error.value = '请输入当前密码')
  if (newPassword.value.length < 8) return void (error.value = '新密码至少 8 位')
  if (newPassword.value !== again.value) return void (error.value = '两次输入的新密码不一样')
  saving.value = true
  try {
    await whileChangingToken(async () => {
      const res = await changePassword(oldPassword.value, newPassword.value)
      auth.setAuth(res.data.token, res.data.username)
    })
    ElMessage.success('密码已修改')
    emit('update:modelValue', false)
  } catch (e: any) {
    error.value = e?.response?.data?.msg || e?.message || '修改失败，请重试'
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.pw-form { display: flex; flex-direction: column; gap: 8px; }
.pw-form label { font-size: 13px; font-weight: 600; color: var(--rc-text-2); }
.pw-form :deep(.el-input) { margin-bottom: 8px; }
.pw-user { position: absolute; width: 1px; height: 1px; opacity: 0; pointer-events: none; }
.pw-error { min-height: 20px; font-size: 13px; line-height: 20px; color: var(--rc-danger); }
.pw-tip { font-size: 12px; line-height: 1.6; color: var(--rc-text-2); }
</style>
