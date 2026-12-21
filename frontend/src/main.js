import { createApp } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import App from './App.vue'
import HomePage from './views/Home.vue'
import ConnectionList from './views/ConnectionList.vue'
import CompareTask from './views/CompareTask.vue'
import DdlExecute from './views/DdlExecute.vue'
import RecheckResult from './views/RecheckResult.vue'
import ReportCenter from './views/ReportCenter.vue'
import MigrateTask from './views/MigrateTask.vue'
import VerifyResult from './views/VerifyResult.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', component: HomePage },
    { path: '/connections', component: ConnectionList },
    { path: '/compare', component: CompareTask },
    { path: '/ddl', component: DdlExecute },
    { path: '/recheck', component: RecheckResult },
    { path: '/migrate', component: MigrateTask },
    { path: '/verify', component: VerifyResult },
    { path: '/reports', component: ReportCenter }
  ]
})

createApp(App).use(router).use(ElementPlus).mount('#app')
