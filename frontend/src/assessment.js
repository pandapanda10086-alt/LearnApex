export const assessmentPanel = {
  props: ['user', 'course'],
  data: () => ({
    plans: [], title: '', mode: 'ADAPTIVE', depth: 3, duration: 120, selection: [], attempt: null, planId: null,
    pending: null, analytics: null, busy: false, message: '',
  }),
  mounted() { this.load() },
  methods: {
    async request(path, method = 'GET', body) {
      this.busy = true
      this.message = ''
      try {
        const response = await fetch('/api/v1' + path, {
          method, headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': this.user.csrfToken },
          body: body === undefined ? undefined : JSON.stringify(body),
        })
        if (!response.ok) throw Error('操作失败（' + response.status + '）')
        return response.status === 204 ? {} : await response.json()
      } catch (error) { this.message = error.message; return null }
      finally { this.busy = false }
    },
    coursePath() { return '/courses/' + this.course.id },
    async load() {
      this.plans = await this.request(this.coursePath() + '/assessments') ?? []
      if (this.user.role === 'STUDENT') {
        const id = sessionStorage.getItem('assessment:' + this.user.id + ':' + this.course.id)
        if (id && this.plans.some(plan => plan.id === id)) await this.open(id, false)
      }
    },
    async build() {
      const result = await this.request(this.coursePath() + '/assessments', 'POST',
        { title: this.title, depth: this.depth, durationSeconds: this.duration, mode: this.mode })
      if (result) { await this.load(); this.message = result.failure ?? '构建完成，等待发布。' }
    },
    async publish(id) {
      if (await this.request(this.coursePath() + '/assessments/' + id + '/publish', 'POST')) await this.load()
    },
    async open(id, start = true) {
      const result = await this.request('/assessments/' + id + (start ? '/attempts' : '/attempt'), start ? 'POST' : 'GET')
      if (result) {
        this.planId = id; this.attempt = result; this.selection = []; this.pending = null
        sessionStorage.setItem('assessment:' + this.user.id + ':' + this.course.id, id)
      }
    },
    async submit() {
      const selection = [...this.selection].sort((a, b) => a - b)
      if (!this.pending || JSON.stringify(this.pending.selection) !== JSON.stringify(selection))
        this.pending = { eventId: crypto.randomUUID(), versionId: this.attempt.question.id, selection }
      const result = await this.request('/assessments/' + this.planId + '/answers', 'POST', this.pending)
      if (result) { this.attempt = result; this.selection = []; this.pending = null }
    },
    async stats() { this.analytics = await this.request(this.coursePath() + '/analytics') },
  },
  template: `<section>
    <h3>自适应测评</h3>
    <p role="status">{{message}}</p>
    <form v-if="user.role === 'TEACHER'" @submit.prevent="build">
      <p><label>计划名称 <input v-model.trim="title" required maxlength="120"></label></p>
      <p><label>题数上限 <input v-model.number="depth" type="number" min="1" max="10" required></label>
      <label>限时（秒） <input v-model.number="duration" type="number" min="60" max="3600" required></label></p>
      <label>组卷方式 <select v-model="mode"><option value="ADAPTIVE">自适应</option><option value="FIXED">固定题序</option></select></label>
      <button :disabled="busy">从已发布题库构建</button>
    </form>
    <ul><li v-for="plan in plans" :key="plan.id">
      {{plan.title}} · {{plan.mode === 'FIXED' ? '固定题序' : '自适应'}} · {{plan.depth}} 题 · {{plan.duration_sec}} 秒
      <template v-if="user.role === 'TEACHER'">
        <span> {{ {READY:'待发布', PUBLISHED:'已发布', FAILED:'构建失败', BUILDING:'构建中'}[plan.state] }} {{plan.failure}}</span>
        <details v-if="plan.input_digest"><summary>构建记录</summary>
          <p>算法 {{plan.algorithm_version}}</p><p>输入摘要 {{plan.input_digest}}</p><p>产物摘要 {{plan.artifact_digest}}</p>
        </details>
        <button v-if="plan.state === 'READY'" :disabled="busy" @click="publish(plan.id)">发布</button>
      </template>
      <button v-else :disabled="busy" @click="open(plan.id)">开始或续答</button>
    </li></ul>
    <form v-if="attempt?.state === 'OPEN'" @submit.prevent="submit" :key="attempt.question.id">
      <p>截止 {{new Date(attempt.expiresAt).toLocaleString()}}</p>
      <fieldset><legend>第 {{attempt.step}} 题 {{attempt.question.stem}}</legend>
        <label v-for="(option,index) in attempt.question.options" :key="index" style="display:block">
          <input v-if="attempt.question.type === 'MULTIPLE'" type="checkbox" :value="index" v-model="selection">
          <input v-else type="radio" name="assessment-answer" :checked="selection[0] === index" @change="selection = [index]">
          {{option}}
        </label>
      </fieldset>
      <button :disabled="busy || !selection.length">提交答案</button>
      <button type="button" :disabled="busy" @click="open(planId, false)">刷新作答状态</button>
    </form>
    <section v-if="attempt?.report">
      <h4>{{attempt.state === 'EXPIRED' ? '超时结算' : '测评报告'}}</h4>
      <ul><li v-for="point in attempt.report" :key="point.id">
        {{point.name}} · {{ {OBSERVED:'实测', INFERRED:'推断', UNKNOWN:'未知'}[point.evidence] }}
        <template v-if="point.observed">· 正确 {{point.correct}} / {{point.observed}}</template>
      </li></ul>
    </section>
    <section v-if="user.role === 'TEACHER'">
      <h4>教学统计</h4>
      <button :disabled="busy" @click="stats">加载统计</button>
      <a :href="'/api/v1' + coursePath() + '/analytics?csv=true'">导出 CSV</a>
      <p v-if="analytics?.empty">暂无已结算样本。</p>
      <template v-else-if="analytics">
        <p>完成 {{analytics.completed}} · 超时 {{analytics.expired}}</p>
        <ul><li v-for="point in analytics.points" :key="point.id">
          {{point.name}} · 正确 {{point.correct}} / {{point.observed}} {{point.weak ? '· 薄弱' : ''}}
        </li></ul>
      </template>
    </section>
  </section>`,
}
