export const learnerPanel = {
  props: ['user', 'course', 'lessonId'],
  data: () => ({ recommendations: null, sessions: [], session: null, turns: [], text: '', draft: '', message: '', busy: false }),
  mounted() { this.load() },
  beforeUnmount() { this.observer?.disconnect() },
  methods: {
    fetch(path, method = 'GET', body) {
      return fetch('/api/v1' + path, { method, headers: {
        'Content-Type': 'application/json', 'X-CSRF-Token': this.user.csrfToken,
      }, body: body === undefined ? undefined : JSON.stringify(body) })
    },
    async dataAt(path) {
      const response = await this.fetch(path)
      if (!response.ok) throw Error('无法读取数据（' + response.status + '）')
      return response.json()
    },
    mountedRecommendations() {
      if (!this.recommendations?.courses.length) return
      this.observer?.disconnect()
      this.observer = new IntersectionObserver(entries => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue
          this.observer.unobserve(entry.target)
          this.acknowledge(entry.target.dataset.exposure, 'SHOWN')
        }
      }, { threshold: 0.5 })
      this.$el.querySelectorAll('[data-exposure]').forEach(element => this.observer.observe(element))
    },
    async acknowledge(id, action) {
      try { await this.fetch('/recommendations/exposures/' + id, 'PUT', { action }) }
      catch { /* Recommendations remain usable when telemetry is unavailable. */ }
    },
    async pick(item) {
      await this.acknowledge(item.exposureId, 'CLICKED')
      this.$emit('open-course', item.id)
    },
    async load() {
      try {
        this.recommendations = await this.dataAt('/recommendations')
        await this.$nextTick()
        this.mountedRecommendations()
        this.sessions = await this.dataAt('/chat/sessions')
      } catch (error) { this.message = error.message }
    },
    async open(id) {
      try { this.turns = await this.dataAt('/chat/sessions/' + id); this.session = id }
      catch (error) { this.message = error.message }
    },
    async start() {
      const response = await this.fetch('/chat/sessions', 'POST', {
        courseId: this.course?.id, lessonId: this.lessonId, title: this.course?.title?.slice(0, 120) ?? '学习答疑',
      })
      if (!response.ok) { this.message = '无法创建会话。'; return }
      const { id } = await response.json()
      await this.load(); await this.open(id)
    },
    async remove() {
      const response = await this.fetch('/chat/sessions/' + this.session, 'DELETE')
      if (!response.ok) { this.message = '无法删除会话。'; return }
      this.session = null; this.turns = []; await this.load()
    },
    async ask() {
      this.busy = true; this.draft = ''; this.message = ''
      const question = this.text
      try {
        const response = await this.fetch('/chat/sessions/' + this.session + '/messages', 'POST', { text: question })
        if (!response.ok) throw Error({
          429: '提问过于频繁，请稍后重试。', 503: '模型服务暂不可用。', 409: '上一条回答仍在处理中。',
        }[response.status] ?? '提问失败。')
        const reader = response.body.getReader()
        const decoder = new TextDecoder()
        let buffer = '', done = false
        while (true) {
          const part = await reader.read()
          if (part.done) break
          buffer += decoder.decode(part.value, { stream: true })
          let separator
          while ((separator = buffer.indexOf('\n\n')) >= 0) {
            const event = buffer.slice(0, separator).split('\n')
            buffer = buffer.slice(separator + 2)
            const data = JSON.parse(event[1].slice(6))
            if (event[0] === 'event: delta') this.draft += data
            if (event[0] === 'event: error') this.message = data
            if (event[0] === 'event: done') done = true
          }
        }
        if (done) this.text = ''
        else if (!this.message) this.message = '回答中断，请重试。'
        await this.open(this.session)
      } catch (error) { this.message = error.message }
      finally { this.busy = false; this.draft = '' }
    },
  },
  template: `<section>
    <h2>个性化推荐</h2>
    <button :disabled="busy" @click="load">更新推荐</button>
    <p v-if="recommendations && !recommendations.courses.length">暂没有可推荐的课程。</p>
    <ul v-if="recommendations">
      <li v-for="item in recommendations.courses" :key="item.id" :data-exposure="item.exposureId">
        <button @click="pick(item)">{{item.title}}</button> · {{item.reason}}
      </li>
      <li v-for="item in recommendations.weakPoints" :key="item.id">建议复习 {{item.name}}</li>
      <li v-for="item in recommendations.resources" :key="item.id"><a :href="item.url" target="_blank" rel="noopener noreferrer">{{item.title}}</a></li>
    </ul>
    <h2>AI 答疑</h2>
    <p role="status">{{message}}</p>
    <button :disabled="busy" @click="start">{{lessonId ? '就本节提问' : '新会话'}}</button>
    <button v-for="item in sessions" :key="item.id" :disabled="busy" @click="open(item.id)">{{item.title}}</button>
    <section v-if="session">
      <button :disabled="busy" @click="remove">删除当前会话</button>
      <div v-for="(turn,index) in turns" :key="index">
        <p>问 {{turn.question}}</p><p style="white-space:pre-wrap">答 {{turn.answer}} {{turn.status === 'FAILED' ? '（中断）' : ''}}</p>
      </div>
      <p v-if="draft" aria-live="polite" style="white-space:pre-wrap">{{draft}}</p>
      <form @submit.prevent="ask"><label>问题 <textarea v-model.trim="text" maxlength="2000" required></textarea></label>
        <button :disabled="busy">提问</button></form>
    </section>
  </section>`,
}
