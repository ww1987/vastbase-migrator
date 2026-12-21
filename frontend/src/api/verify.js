import http from './http'

export function createVerifyTask(data) {
  return http.post('/verify-tasks', data)
}

export function listVerifyTasks(migrateTaskId) {
  return http.get('/verify-tasks', { params: migrateTaskId ? { migrateTaskId } : {} })
}

export function getVerifyResult(id, params) {
  return http.get(`/verify-tasks/${id}/result`, { params })
}
