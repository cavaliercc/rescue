import { taskApi } from '@/api/task'

/** 手动补传照片，用坐席令牌：当前身份选的是技师，或本机没存坐席令牌时，现登录一次 */
export async function uploadTaskPhotos(caseId: string, taskId: string) {
  const asTech = ['hu', 'chen'].includes(localStorage.getItem('token_source') ?? '')
  let token = asTech ? null : localStorage.getItem('esb_token')
  if (!token) {
    try {
      token = (await taskApi.autoLogin()).token
    } catch {
      // 登录不上就不带令牌，后端用它缓存的那个
    }
  }
  await taskApi.autoUpload(caseId, taskId, token || undefined)
}
