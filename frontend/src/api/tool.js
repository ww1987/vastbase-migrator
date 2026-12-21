import http from './http'

export function checkTools() {
  return http.get('/tools/check')
}

export function updateVastbaseHome(data) {
  return http.put('/tools/home', data)
}
