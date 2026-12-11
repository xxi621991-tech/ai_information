// 前端入口。
// 创建 Vue 应用，安装路由，加载全站样式，最后把应用挂到首页的容器。
import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import './styles.css'

createApp(App).use(router).mount('#root')

