import http from './http'

export function listDdl(compareTaskId) {
  return http.get(`/compare-tasks/${compareTaskId}/ddl`)
}

export function generateDdl(compareTaskId) {
  return http.post(`/compare-tasks/${compareTaskId}/ddl/generate`)
}

export function executeDdl(compareTaskId) {
  return http.post(`/compare-tasks/${compareTaskId}/ddl/execute`)
}

export function downloadBatch(compareTaskId, batch) {
  return http.get(`/compare-tasks/${compareTaskId}/ddl/file`, { params: { batch } })
}

export function replaceDdl(compareTaskId, ddlId, sqlText) {
  return http.put(`/compare-tasks/${compareTaskId}/ddl/${ddlId}`, { sqlText })
}

export function retryDdl(compareTaskId, ddlId) {
  return http.post(`/compare-tasks/${compareTaskId}/ddl/${ddlId}/retry`)
}
