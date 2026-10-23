<template>
  <MultiOrderView mode="predispatch" />
</template>

<script setup lang="ts">
// 多任务预派单 = 多订单发起 + 预派单。单独包一层而不是两个路由直接指向 MultiOrderView：
// MainLayout 的 <keep-alive> 按组件缓存，同一个组件挂两个路由会共用一个实例、两页数据串在一起。
import MultiOrderView from './MultiOrderView.vue'

defineOptions({ name: 'MultiPreDispatchView' })
</script>
