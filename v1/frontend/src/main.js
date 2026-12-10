import { createApp } from 'vue'
import { ElAlert, ElButton, ElInput, ElOption, ElSelect, ElTable, ElTableColumn, ElTag } from 'element-plus'
import 'element-plus/es/components/alert/style/css'
import 'element-plus/es/components/button/style/css'
import 'element-plus/es/components/input/style/css'
import 'element-plus/es/components/select/style/css'
import 'element-plus/es/components/table/style/css'
import 'element-plus/es/components/tag/style/css'
import App from './App.vue'
import './styles.css'

const app = createApp(App)
for (const component of [ElAlert, ElButton, ElInput, ElOption, ElSelect, ElTable, ElTableColumn, ElTag]) {
  app.component(component.name, component)
}
app.mount('#app')
