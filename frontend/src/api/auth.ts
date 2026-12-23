import http from './http'

export interface LoginParams {
  username: string
  password: string
}

export interface LoginResult {
  token: string
  username: string
}

/** 失败不弹窗，由登录页显示在表单里 */
export const login = (params: LoginParams) =>
  http.post<never, { code: number; msg: string; data: LoginResult }>('/api/auth/login', params, { silent: true })

/** 改自己的密码；旧令牌全部作废，返回新令牌 */
export const changePassword = (oldPassword: string, newPassword: string) =>
  http.post<never, { code: number; msg: string; data: LoginResult }>(
    '/api/auth/password', { oldPassword, newPassword }, { silent: true },
  )
