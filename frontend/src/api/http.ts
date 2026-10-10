import axios from 'axios'
import { ElMessage } from 'element-plus'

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

http.interceptors.response.use(
  (response) => {
    const data = response.data
    if (data.code !== 200) {
      if (!response.config.silent) ElMessage.error(data.msg || '请求失败')
      return Promise.reject(new Error(data.msg))
    }
    return data
  },
  (error) => {
    if (!error.config?.silent) ElMessage.error(error.response?.data?.msg || '网络错误')
    return Promise.reject(error)
  },
)

export default http
