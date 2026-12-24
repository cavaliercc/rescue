<template>
  <el-dialog
    :model-value="modelValue" title="添加到手机桌面" width="min(420px, 92vw)" append-to-body
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p class="ins-lead">{{ GUIDES[guide].lead }}</p>
    <ol class="ins-steps">
      <li v-for="step in GUIDES[guide].steps" :key="step">{{ step }}</li>
    </ol>
    <p v-if="guide !== 'desktop'" class="ins-tip">第一次从桌面打开，可能要重新登录一次。</p>
    <template #footer>
      <el-button type="primary" @click="emit('update:modelValue', false)">知道了</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { installGuide, type InstallGuide } from '@/utils/install'

defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [open: boolean] }>()

const guide = installGuide()
const GUIDES: Record<InstallGuide, { lead: string; steps: string[] }> = {
  wechat: {
    lead: '微信里不能直接添加，要先换到手机自带的浏览器：',
    steps: ['点右上角「…」，选「在浏览器打开」', '在浏览器里登录，再点一次菜单里的「添加到手机桌面」，照提示做'],
  },
  ios: {
    lead: '推荐用 Safari 打开本页，然后：',
    steps: ['点「分享」按钮（方框加向上箭头；找不到就先点「…」）', '往下滑，点「添加到主屏幕」', '点右上角「添加」'],
  },
  android: {
    lead: '在浏览器里操作：',
    steps: ['打开浏览器的菜单（一般是「⋮」或「≡」）', '点「添加到主屏幕」「安装应用」或「添加到桌面」', '没有这一项，就换 Chrome 或 Edge 打开；如果提示没有权限，到系统设置里允许浏览器「创建桌面快捷方式」'],
  },
  desktop: {
    lead: '用手机浏览器打开本页网址并登录，再点左上角菜单，最下面有「添加到手机桌面」。',
    steps: [],
  },
}
</script>

<style scoped>
.ins-lead { color: var(--rc-text); font-size: 14px; line-height: 1.7; }
.ins-steps { margin: 10px 0 0; padding-left: 22px; list-style: decimal; color: var(--rc-text); font-size: 14px; line-height: 1.7; }
.ins-steps li + li { margin-top: 8px; }
.ins-tip { margin-top: 14px; color: var(--rc-text-3); font-size: 13px; line-height: 1.6; }
</style>
