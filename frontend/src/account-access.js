export const accountAccess = {
  data: () => ({ mode: '', email: '', username: '', password: '', code: '', busy: false, message: '' }),
  methods: {
    select(mode) { this.mode = mode; this.password = ''; this.code = ''; this.message = '' },
    async submit() {
      const options = {
        register: ['/register', { username: this.username, email: this.email, password: this.password }, 'verify'],
        verify: ['/email/verify', { code: this.code }, ''],
        forgot: ['/password/forgot', { email: this.email }, 'reset'],
        reset: ['/password/reset', { code: this.code, password: this.password }, ''],
      }
      const mode = this.mode
      const [path, data, next] = options[mode]
      this.busy = true
      this.message = ''
      try {
        const response = await fetch('/api/v1/auth' + path, {
          method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data),
        })
        if (!response.ok) throw Error({
          422: '输入无效，或代码已失效。', 409: '用户名或邮箱已被使用。',
          429: '请求过于频繁，请一分钟后再试。', 503: '邮件服务暂不可用。',
        }[response.status] ?? '请求失败，请重试。')
        this.select(next)
        this.message = next ? '如果输入符合条件，请查看邮箱并输入邮件代码。' :
          mode === 'verify' ? '邮箱已验证，可以登录。' : '密码已更新，请用新密码登录。'
      } catch (error) { this.message = error.message }
      finally { this.busy = false }
    },
  },
  template: `<section>
    <p role="status">{{message}}</p>
    <button type="button" :disabled="busy" @click="select('register')">注册学生账号</button>
    <button type="button" :disabled="busy" @click="select('verify')">验证邮箱</button>
    <button type="button" :disabled="busy" @click="select('forgot')">找回密码</button>
    <button type="button" :disabled="busy" @click="select('reset')">已收到重置代码</button>
    <form v-if="mode" @submit.prevent="submit">
      <h2>{{ {register:'注册', verify:'验证邮箱', forgot:'找回密码', reset:'重置密码'}[mode] }}</h2>
      <p v-if="mode === 'register'"><label>用户名 <input v-model.trim="username" required minlength="3" maxlength="64"></label></p>
      <p v-if="mode === 'register' || mode === 'forgot'"><label>邮箱 <input v-model.trim="email" type="email" maxlength="254" required></label></p>
      <p v-if="mode === 'reset' || mode === 'verify'"><label>邮件代码 <input v-model.trim="code" required minlength="43" maxlength="43"></label></p>
      <p v-if="mode === 'register' || mode === 'reset'"><label>新密码 <input v-model="password" type="password" required minlength="12" maxlength="72" autocomplete="new-password"></label></p>
      <button :disabled="busy">提交</button>
      <button type="button" :disabled="busy" @click="select('')">取消</button>
    </form>
  </section>`,
}
