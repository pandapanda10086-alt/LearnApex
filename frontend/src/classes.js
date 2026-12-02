export const classesPanel = {
  props: ['course', 'user'],
  data: () => ({ rows: [], name: '', teacher: '', student: '', selected: '', report: null, message: '' }),
  mounted() { this.refresh() },
  methods: {
    async call(path, method = 'GET', data) {
      this.message = ''
      try {
        const response = await fetch('/api/v1' + path, {
          method, headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': this.user.csrfToken },
          body: data === undefined ? undefined : JSON.stringify(data),
        })
        if (!response.ok) throw Error('班级操作失败（' + response.status + '）')
        return response.status === 204 ? {} : await response.json()
      } catch (error) { this.message = error.message; return null }
    },
    async refresh() { this.rows = await this.call('/courses/' + this.course.id + '/classes') ?? [] },
    async create() {
      if (await this.call('/courses/' + this.course.id + '/classes', 'POST', { name: this.name, teacher: this.teacher })) {
        this.name = ''; this.teacher = ''; await this.refresh()
      }
    },
    async enroll() {
      if (await this.call('/classes/' + this.selected + '/students', 'PUT', { username: this.student })) {
        this.student = ''; this.message = '学生已加入班级。'
      }
    },
    async stats(id) { this.report = await this.call('/classes/' + id + '/analytics') },
    label(code) {
      return { RECENTLY_INACTIVE: '近期未参与', LOW_MASTERY: '掌握度偏低', INSUFFICIENT_EVIDENCE: '证据不足' }[code]
    },
  },
  template: `<section><h3>班级学情</h3>
    <p role="status">{{message}}</p>
    <template v-if="user.role === 'ADMIN'">
      <form @submit.prevent="create">
        <label>班级 <input v-model.trim="name" required maxlength="120"></label>
        <label>授课教师账号 <input v-model.trim="teacher" required maxlength="64"></label>
        <button>建立班级</button>
      </form>
      <form v-if="rows.length" @submit.prevent="enroll">
        <label>班级 <select v-model="selected" required><option value="">请选择</option>
          <option v-for="row in rows" :value="row.id" :key="row.id">{{row.name}}</option>
        </select></label>
        <label>学生账号 <input v-model.trim="student" required maxlength="64"></label>
        <button>加入班级</button>
      </form>
    </template>
    <template v-else>
      <p v-if="!rows.length">本课程暂无授权班级。</p>
      <button v-for="row in rows" :key="row.id" @click="stats(row.id)">{{row.name}}</button>
      <section v-if="report">
        <h4>{{report.name}} · 近 {{report.days}} 天</h4>
        <p>每个知识点至少 {{report.minimumEvidence}} 条作答证据，低于 {{report.lowThreshold * 100}}% 时提示巩固。</p>
        <ul><li v-for="student in report.students" :key="student.id">
          {{student.nickname}} · 学习事件 {{student.recentEvents}} · 作答 {{student.recentAnswers}}
          · {{student.alerts.map(label).join('、') || '暂无预警'}}
        </li></ul>
        <ul><li v-for="point in report.points" :key="point.id">
          {{point.name}} · 掌握 {{point.mastered}} / 巩固中 {{point.developing}} / 偏低 {{point.low}} / 证据不足 {{point.insufficient}}
        </li></ul>
      </section>
    </template>
  </section>`,
}
