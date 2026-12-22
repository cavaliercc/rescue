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
