import http from './http'

export function createCompareTask(data) {
  return http.post('/compare-tasks', data)
}

export function listCompareTasks() {
  return http.get('/compare-tasks')
}

export function listDiffs(compareTaskId, params) {
  return http.get(`/compare-tasks/${compareTaskId}/diffs`, { params })
}

export function recheck(compareTaskId) {
  return http.post(`/compare-tasks/${compareTaskId}/recheck`)
}

export function recheckView(compareTaskId) {
  return http.get(`/compare-tasks/${compareTaskId}/recheck-view`)
}
