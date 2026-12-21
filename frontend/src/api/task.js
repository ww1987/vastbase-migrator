import http from './http'

export function getTaskStatus(taskId) {
  return http.get(`/tasks/${taskId}/status`)
}

export function getTaskLogs(taskId, afterSeq = 0) {
  return http.get(`/tasks/${taskId}/logs`, { params: { afterSeq } })
}

export function cancelTask(taskId) {
  return http.post(`/tasks/${taskId}/cancel`)
}
