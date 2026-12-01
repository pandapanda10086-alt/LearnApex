export const bankPanel = {
  props: ['course', 'user'],
  data: () => ({
    points: [], versions: [], point: { code: '', name: '', description: '' }, pointId: null,
    question: { type: 'SINGLE', stem: '', options: '', answer: '', explanation: '', difficulty: 1, combinations: '' },
    questionId: null, reviewer: '', note: '', busy: false, message: '',
  }),
  computed: {
    endpoint() { return '/api/v1/courses/' + this.course.id + '/bank' },
    editable() { return this.user.role === 'TEACHER' && this.course.state !== 'ARCHIVED' },
  },
  mounted() { this.load() },
  methods: {
    async send(path = '', method = 'GET', payload) {
      this.busy = true
      try {
        const response = await fetch(this.endpoint + path, {
          method,
          headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': this.user.csrfToken },
          body: payload === undefined ? undefined : JSON.stringify(payload),
        })
        if (!response.ok) throw new Error({
          401: '请重新登录。', 403: '当前账号无权操作，作者不能审核自己的题目。',
          404: '题库或条目不可访问。', 409: '编号重复，或当前状态不允许此操作。',
          422: '请检查题型、答案、难度及知识点组合。',
        }[response.status] ?? '题库服务暂不可用。')
        return response.status === 204 ? {} : await response.json()
      } catch (error) {
        this.message = error.message
        return null
      } finally { this.busy = false }
    },
    async assignReviewer() {
      const result = await this.send('/reviewers', 'PUT', { username: this.reviewer })
      if (result) { this.reviewer = ''; this.message = '教师已获此课程的维护和审核权限。' }
    },
    async load() {
      const result = await this.send()
      if (result) { this.points = result.points; this.versions = result.versions }
    },
    editPoint(point) {
      this.pointId = point.id
      this.point = { code: point.code, name: point.name, description: point.description }
    },
    async savePoint() {
      const result = await this.send(this.pointId ? '/points/' + this.pointId : '/points',
        this.pointId ? 'PUT' : 'POST', this.point)
      if (result) {
        this.pointId = null; this.point = { code: '', name: '', description: '' }
        this.message = '知识点已保存。'; await this.load()
      }
    },
    useVersion(version) {
      this.questionId = version.question_id
      this.question = { ...version, options: version.options.join('\n'),
        answer: version.answer.map(index => index + 1).join(','),
        combinations: version.combinations.map(group => group.join(',')).join('\n') }
    },
    async saveQuestion() {
      const question = this.question
      const answer = question.answer.trim().split(/\s*[,，]\s*/).map(item => /^\d+$/.test(item) ? Number(item) - 1 : -1)
      const result = await this.send(this.questionId ? '/questions/' + this.questionId + '/versions' : '/questions',
        'POST', { type: question.type, stem: question.stem, difficulty: question.difficulty,
          explanation: question.explanation, answer,
          options: question.type === 'JUDGMENT' ? ['正确','错误'] : question.options.split('\n').map(x => x.trim()).filter(Boolean),
          combinations: question.combinations.trim().split('\n').map(line => line.trim().split(/\s*[,，]\s*/)) })
      if (result) {
        this.questionId = null
        this.question = { type: 'SINGLE', stem: '', options: '', answer: '', explanation: '', difficulty: 1, combinations: '' }
        this.message = '题目草稿已保存。'; await this.load()
      }
    },
    async transition(version, action, approval) {
      const body = action === 'review' ? { approved: approval, note: this.note } : undefined
      const result = await this.send('/versions/' + version.id + '/' + action, 'POST', body)
      if (result) { this.note = ''; this.message = '状态已更新。'; await this.load() }
    },
    pointName(id) { return this.points.find(point => point.id === id)?.name ?? id },
    stateName(state) {
      return { DRAFT: '草稿', PENDING: '待审核', APPROVED: '审核通过', REJECTED: '退回', PUBLISHED: '已发布' }[state]
    },
  },
  template: `<section>
    <h3>知识点与题库</h3>
    <form v-if="user.role === 'ADMIN' && course.state !== 'ARCHIVED'" @submit.prevent="assignReviewer">
      <label>授予课程维护和审核权限的教师账号 <input v-model.trim="reviewer" required maxlength="64"></label>
      <button :disabled="busy">授权</button>
    </form>
    <p role="status">{{message}}</p>
    <ul><li v-for="item in points" :key="item.id">
      {{item.id}} · {{item.code}} · {{item.name}} {{item.description}}
      <button v-if="editable" @click="editPoint(item)">编辑知识点</button>
    </li></ul>
    <form v-if="editable" @submit.prevent="savePoint">
      <label>编码 <input v-model.trim="point.code" required pattern="[A-Za-z0-9_\\-]+" maxlength="64"></label>
      <label>名称 <input v-model.trim="point.name" required maxlength="120"></label>
      <label>说明 <input v-model="point.description" maxlength="2000"></label>
      <button :disabled="busy">{{pointId ? '更新知识点' : '添加知识点'}}</button>
    </form>
    <form v-if="editable" @submit.prevent="saveQuestion">
      <h4>{{questionId ? '建立新版本，题目 ' + questionId : '新建题目'}}</h4>
      <p><label>题型 <select v-model="question.type"><option value="SINGLE">单选</option><option value="MULTIPLE">多选</option><option value="JUDGMENT">判断</option></select></label></p>
      <p><label>题干 <textarea v-model="question.stem" required maxlength="12000"></textarea></label></p>
      <p v-if="question.type !== 'JUDGMENT'"><label>选项，每行一项 <textarea v-model="question.options" required></textarea></label></p>
      <p v-else>判断题选项为 1 正确、2 错误。</p>
      <p><label>答案序号，从 1 起，多项逗号分隔 <input v-model="question.answer" required></label></p>
      <p><label>难度 <input type="number" v-model.number="question.difficulty" min="1" max="5" required></label></p>
      <p><label>解析 <textarea v-model="question.explanation" maxlength="12000"></textarea></label></p>
      <p><label>知识点组合，每行一组，组内编号用逗号分隔 <textarea v-model="question.combinations" required></textarea></label></p>
      <button :disabled="busy">保存草稿</button>
      <button v-if="questionId" type="button" @click="questionId = null">改为新题</button>
    </form>
    <p v-if="editable && versions.some(v => v.state === 'PENDING' && v.author_id !== user.id)">
      <label>审核意见 <textarea v-model="note" maxlength="2000"></textarea></label>
    </p>
    <article v-for="version in versions" :key="version.id">
      <h4>题目 {{version.question_id}} · v{{version.version}} · {{stateName(version.state)}}{{version.active ? ' · 当前生效' : ''}}</h4>
      <p>{{version.stem}}（难度 {{version.difficulty}}）</p>
      <ol><li v-for="(option,index) in version.options" :key="index">{{option}}{{version.answer.includes(index) ? ' ✓' : ''}}</li></ol>
      <p>{{version.explanation}}</p>
      <p>组合 {{version.combinations.map(group => group.map(pointName).join('、')).join(' / ')}}</p>
      <p v-if="version.review_note">审核意见 {{version.review_note}}</p>
      <template v-if="editable">
        <button :disabled="busy" @click="useVersion(version)">复制为新版本</button>
        <button v-if="version.state === 'DRAFT' && version.author_id === user.id" :disabled="busy" @click="transition(version,'submit')">提交审核</button>
        <template v-if="version.state === 'PENDING' && version.author_id !== user.id">
          <button :disabled="busy || !note.trim()" @click="transition(version,'review',true)">通过</button>
          <button :disabled="busy || !note.trim()" @click="transition(version,'review',false)">退回</button>
        </template>
        <button v-if="version.state === 'APPROVED'" :disabled="busy" @click="transition(version,'publish')">发布版本</button>
      </template>
    </article>
  </section>`,
}
