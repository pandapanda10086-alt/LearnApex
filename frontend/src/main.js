import { createApp } from 'vue/dist/vue.esm-bundler.js'

createApp({
  data: () => ({
    user: null, username: '', password: '', currentPassword: '', newPassword: '',
    courseId: '', course: null, targetId: '', message: '', busy: false,
  }),
  async mounted() {
    try {
      const response = await fetch('/api/v1/auth/me')
      if (response.ok) this.user = await response.json()
    } catch {
      this.message = '无法连接业务服务。'
    }
  },
  methods: {
    async run(path, method = 'GET', payload = undefined, onSuccess = () => {}) {
      this.busy = true
      this.message = ''
      try {
        const response = await fetch('/api/v1' + path, {
          method,
          headers: {
            'Content-Type': 'application/json',
            'X-CSRF-Token': this.user?.csrfToken ?? '',
          },
          body: payload === undefined ? undefined : JSON.stringify(payload),
        })
        if (!response.ok) {
          if (response.status === 401) { this.user = null; this.course = null }
          this.message = ({
            401: '账号、密码或会话无效。', 403: '操作未获授权或原密码错误。',
            404: '资源不可访问。', 422: '新密码至少 12 个字符、最多 72 个 UTF-8 字节，并且应与原密码不同。',
            429: '尝试过于频繁，请稍后重试。', 503: '会话服务暂不可用。',
          })[response.status] ?? '操作失败，请重试。'
          return
        }
        onSuccess(response.status === 204 ? null : await response.json())
      } catch {
        this.message = '无法连接业务服务。'
      } finally {
        this.busy = false
      }
    },
    async signIn() {
      await this.run('/auth/login', 'POST', { username: this.username, password: this.password },
        user => { this.user = user })
      this.password = ''
    },
    signOut() {
      return this.run('/auth/logout', 'POST', undefined, () => {
        this.user = null; this.course = null; this.message = '已退出。'
      })
    },
    async changePassword() {
      await this.run('/auth/password', 'PUT', {
        currentPassword: this.currentPassword, newPassword: this.newPassword,
      }, () => { this.user = null; this.course = null; this.message = '密码已更新，请重新登录。' })
      this.currentPassword = this.newPassword = ''
    },
    loadCourse() {
      this.course = null
      return this.run('/courses/' + encodeURIComponent(this.courseId), 'GET', undefined,
        course => { this.course = course })
    },
    disable() {
      return this.run('/admin/users/' + encodeURIComponent(this.targetId) + '/disable', 'PUT',
        undefined, () => { this.message = '账号已停用，会话已失效。' })
    },
  },
  template: `<main style="max-width:42rem;margin:4rem auto;padding:0 1rem;font:1rem system-ui">
    <h1>LearnApex</h1>
    <p role="status">{{message}}</p>
    <form v-if="!user" @submit.prevent="signIn">
      <p><label>账号 <input v-model.trim="username" required autocomplete="username"></label></p>
      <p><label>密码 <input v-model="password" type="password" required autocomplete="current-password"></label></p>
      <button :disabled="busy">登录</button>
    </form>
    <template v-else>
      <p>{{user.username}} · {{ {STUDENT:'学生', TEACHER:'教师', ADMIN:'管理员'}[user.role] }}</p>
      <button :disabled="busy" @click="signOut">退出</button>
      <h2>课程访问</h2>
      <form @submit.prevent="loadCourse">
        <label>课程编号 <input v-model.trim="courseId" inputmode="numeric" pattern="[0-9]+" required></label>
        <button :disabled="busy">查看</button>
      </form>
      <article v-if="course"><h3>{{course.title}}</h3><p>{{course.description}}</p></article>
      <h2>修改密码</h2>
      <form @submit.prevent="changePassword">
        <p><label>原密码 <input v-model="currentPassword" type="password" autocomplete="current-password" required></label></p>
        <p><label>新密码 <input v-model="newPassword" type="password" autocomplete="new-password" minlength="12" required></label></p>
        <button :disabled="busy">保存密码</button>
      </form>
      <template v-if="user.role === 'ADMIN'">
        <h2>停用账号</h2>
        <form @submit.prevent="disable">
          <label>用户编号 <input v-model.trim="targetId" inputmode="numeric" pattern="[0-9]+" required></label>
          <button :disabled="busy">停用</button>
        </form>
      </template>
    </template>
  </main>`
}).mount('#app')
