import http from './http'

export function listMigrateTasks() {
  return http.get('/migrate-tasks')
}

export function createMigrateTask(data) {
  return http.post('/migrate-tasks', data)
}

export function listSourceTables(sourceConnId, schemaName) {
  return http.get('/migrate-tasks/source-tables', { params: { sourceConnId, schemaName } })
}

export function startMigrateTask(id) {
  return http.post(`/migrate-tasks/${id}/start`)
}

export function retryMigrateTask(id) {
  return http.post(`/migrate-tasks/${id}/retry`)
}

export function retryMigrateTable(id, table) {
  return http.post(`/migrate-tasks/${id}/retry-table`, null, { params: { table } })
}

export function getMigrateProgress(id) {
  return http.get(`/migrate-tasks/${id}/progress`)
}

export function getMigrateLog(id, file, offset = 0) {
  return http.get(`/migrate-tasks/${id}/logs`, { params: { file, offset } })
}
