import http from './http'

export function listConnections() {
  return http.get('/connections')
}

export function createConnection(data) {
  return http.post('/connections', data)
}

export function updateConnection(id, data) {
  return http.put(`/connections/${id}`, data)
}

export function deleteConnection(id) {
  return http.delete(`/connections/${id}`)
}

export function testConnection(data) {
  return http.post('/connections/test', data)
}

export function testSavedConnection(id) {
  return http.post(`/connections/${id}/test`)
}
