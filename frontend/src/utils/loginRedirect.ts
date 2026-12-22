import type { LocationQueryValue } from 'vue-router'

const HOME = '/dashboard'

/** 登录后要去的页面。只认站内路径：地址栏里的 redirect 谁都能改，`//别的网站` 会把人带到外面 */
export function loginTarget(redirect: LocationQueryValue | LocationQueryValue[] | undefined): string {
  if (typeof redirect !== 'string' || !/^\/(?![/\\])/.test(redirect) || /^\/welcome\b/.test(redirect)) return HOME
  return redirect
}
