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

export function importExcelTables(file, sourceConnId, schemaName) {
  const form = new FormData()
  form.append('file', file)
  form.append('sourceConnId', sourceConnId)
  form.append('schemaName', schemaName)
  return http.post('/migrate-tasks/import-excel', form, { timeout: 60000 })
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
