import axios from 'axios'
import { ElMessage } from 'element-plus'

const http = axios.create({ baseURL: '/api', timeout: 30000 })

http.interceptors.response.use(
  (resp) => {
    const body = resp.data
    if (body && typeof body.code === 'number') {
      if (body.code !== 0) {
        ElMessage.error(body.message || '操作失败')
        return Promise.reject(body)
      }
      return body.data
    }
    return body
  },
  (err) => {
    let msg = err && err.response && err.response.data && err.response.data.message
    if (!msg) {
      msg = err && err.code === 'ECONNABORTED'
        ? '请求超时，请稍后重试'
        : '网络连接失败，请检查服务是否正常启动后重试'
    }
    ElMessage.error(msg)
    return Promise.reject(err)
  }
)

export default http
