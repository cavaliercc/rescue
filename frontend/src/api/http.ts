import axios from 'axios'
import { ElMessage } from 'element-plus'
import { authToken, sessionExpired } from '@/utils/session'

declare module 'axios' {
  interface AxiosRequestConfig {
    /** 失败时不弹 ElMessage，由调用方自己处理（批量任务逐行记原因，弹窗会刷屏） */
    silent?: boolean
  }
}

const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '',
  timeout: 10000,
  headers: { 'Content-Type': 'application/json' },
})

/** 后端回了，但没成功；`code` 是后端给的错误码 */
export class ApiError extends Error {
  constructor(message: string, public code: number) {
    super(message)
  }
}

/** 一个页面同时发好几个请求，后端一断会弹一摞同样的报错；内容相同的合并成一条并计数 */
function showError(message: string) {
  ElMessage({ type: 'error', message, grouping: true })
}

// 除登录和健康检查外，后端接口都要本系统的登录令牌（和外部平台的 X-Esb-Token 是两回事）
http.interceptors.request.use((config) => {
  const token = authToken()
  if (token) config.headers.set('Authorization', `Bearer ${token}`)
  return config
})

http.interceptors.response.use(
  (response) => {
    const data = response.data
    if (data.code !== 200) {
      if (!response.config.silent) showError(data.msg || '请求失败')
      return Promise.reject(new ApiError(data.msg, data.code))
    }
    return data
  },
  (error) => {
    // HTTP 401 只有本系统的登录校验会回；外部平台的 401 后端都转成了别的错误
    if (error.response?.status === 401) {
      sessionExpired(String(error.config?.headers?.get?.('Authorization') || '').replace(/^Bearer /, ''))
      return Promise.reject(error)
    }
    if (!error.config?.silent) showError(error.response?.data?.msg || '网络错误')
    return Promise.reject(error)
  },
)

export default http
