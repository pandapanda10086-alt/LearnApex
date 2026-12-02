import { createApp } from 'vue/dist/vue.esm-bundler.js'

import { bankPanel } from './bank.js'

import { assessmentPanel } from './assessment.js'
import { learnerPanel } from './learner.js'
import { operationsPanel } from './operations.js'

import { masteryPanel } from './mastery.js'

import { notificationsPanel } from './notifications.js'

import { classesPanel } from './classes.js'

import { accountAccess } from './account-access.js'

createApp({
  components: { bankPanel, assessmentPanel, learnerPanel, operationsPanel, masteryPanel, notificationsPanel, classesPanel, accountAccess },
  data: () => ({
    user: null, username: '', password: '', currentPassword: '', newPassword: '',
    query: '', page: 1, courses: [], course: null, activeLesson: null, progress: 0, pending: null, tagging: null, tagText: '', uploadLesson: null, uploadTitle: '', uploadFile: null, editor: null, targetId: '', message: '', busy: false,
  }),
  async mounted() {
    try {
      const response = await fetch('/api/v1/auth/me')
      if (response.ok) { this.user = await response.json(); await this.search(); await this.restoreCourse() }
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
          if (response.status === 401) { this.user = null; this.course = null; this.editor = null; this.pending = null }
          this.message = ({
            401: '账号、密码或会话无效。', 403: '操作未获授权或原密码错误。',
            404: '资源不可访问。', 422: path === '/auth/password' ? '新密码至少 12 个字符、最多 72 个 UTF-8 字节，并且应与原密码不同。' : '请检查输入。发布课程需要至少一个已发布章节。', 409: '当前状态不允许此操作。',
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
      this.password = ''; if (this.user) await this.search()
    },
    signOut() {
      return this.run('/auth/logout', 'POST', undefined, () => {
        this.user = null; this.course = null; this.editor = null; this.pending = null; this.message = '已退出。'
      })
    },
    async changePassword() {
      await this.run('/auth/password', 'PUT', {
        currentPassword: this.currentPassword, newPassword: this.newPassword,
      }, () => { this.user = null; this.course = null; this.editor = null; this.pending = null; this.message = '密码已更新，请重新登录。' })
      this.currentPassword = this.newPassword = ''
    },
    stateLabel(state) {
      return { DRAFT: '草稿', PUBLISHED: '已发布', ARCHIVED: '已归档' }[state]
    },
    lessonPath(lesson) {
      return '/courses/' + this.course.id + '/lessons/' + lesson.id
    },
    resourcePath(lesson, resource) {
      return this.lessonPath(lesson) + '/resources/' + resource.id
    },
    async restoreCourse() {
      const id = location.hash.match(/^#course-([0-9]+)$/)?.[1]
      if (id) await this.openCourse(id)
    },
    async search(reset = true) {
      if (reset) this.page = 1
      await this.run('/courses?q=' + encodeURIComponent(this.query) + '&page=' + this.page,
        'GET', undefined, courses => { this.courses = courses })
    },
    async turnPage(offset) {
      this.page += offset
      await this.search(false)
    },
    async openCourse(id, resume = true) {
      await this.run('/courses/' + id, 'GET', undefined, course => {
        this.course = course
        history.replaceState(null, '', '#course-' + course.id)
        if (resume) this.activeLesson = course.resumeLessonId ?? course.lessons[0]?.id ?? null
        else if (!course.lessons.some(lesson => lesson.id === this.activeLesson)) this.activeLesson = null
        this.syncProgress()
      })
    },
    syncProgress() {
      this.progress = this.course?.lessons.find(lesson => lesson.id === this.activeLesson)?.progress ?? 0
    },
    editContent(path, item = null, kind = 'course') {
      this.editor = { path, method: item ? 'PUT' : 'POST', kind, title: item?.title ?? '',
        description: item?.description ?? item?.body ?? '', url: item?.url ?? '' }
    },
    async saveContent() {
      const { path, method, title, description, url } = this.editor
      let result
      await this.run(path, method, { title, description, url }, response => {
        result = response?.id ?? this.course?.id
        this.editor = null
      })
      if (result) {
        const id = path === '/courses' ? result : this.course.id
        await this.search()
        await this.openCourse(id, false)
      }
    },
    async changeState(path, action) {
      let succeeded = false
      await this.run(path + '/' + action, 'POST', undefined, () => { succeeded = true })
      if (succeeded) {
        const id = this.course.id
        await this.search()
        await this.openCourse(id, false)
      }
    },
    async uploadResource(lesson) {
      this.busy = true; this.message = ''
      try {
        const data = new FormData()
        data.append('title', this.uploadTitle)
        data.append('file', this.uploadFile)
        const result = await fetch('/api/v1' + this.lessonPath(lesson) + '/files', {
          method: 'POST', headers: { 'X-CSRF-Token': this.user.csrfToken }, body: data,
        })
        if (!result.ok) throw Error('上传失败。请使用 5 MB 以内的 PDF、PNG 或 JPEG。')
        this.uploadLesson = null; this.uploadTitle = ''; this.uploadFile = null
        await this.openCourse(this.course.id, false)
        this.message = '课件已保存为草稿。'
      } catch (error) { this.message = error.message }
      finally { this.busy = false }
    },
    async saveTags(lesson) {
      const points = this.tagText.trim() ? this.tagText.trim().split(/\s*[,，]\s*/) : []
      await this.run(this.lessonPath(lesson) + '/knowledge', 'PUT', { points }, () => {
        this.tagging = null
        lesson.knowledgeIds = points
        this.message = '章节知识点已保存。'
      })
    },
    async saveProgress() {
      const lessonId = this.activeLesson
      const progress = Number(this.progress)
      if (this.pending?.lessonId !== lessonId || this.pending?.progress !== progress) {
        this.pending = { eventId: crypto.randomUUID(), lessonId, progress }
      }
      await this.run('/learning/events', 'POST', this.pending, result => {
        this.pending = null
        this.course.lessons.find(lesson => lesson.id === lessonId).progress = result.progress
        this.course.resumeLessonId = lessonId
        this.progress = result.progress
        this.message = '进度已保存。'
      })
    },

    disable() {
      return this.run('/admin/users/' + encodeURIComponent(this.targetId) + '/disable', 'PUT',
        undefined, () => { this.message = '账号已停用，会话已失效。' })
    },
  },
  template: `<main style="max-width:42rem;margin:4rem auto;padding:0 1rem;font:1rem system-ui">
    <h1>LearnApex</h1>
    <p role="status">{{message}}</p>
    <template v-if="!user">
    <form @submit.prevent="signIn">
      <p><label>账号 <input v-model.trim="username" required autocomplete="username"></label></p>
      <p><label>密码 <input v-model="password" type="password" required autocomplete="current-password"></label></p>
      <button :disabled="busy">登录</button>
    </form>
    <account-access />
    </template>
    <template v-else>
      <p>{{user.username}} · {{ {STUDENT:'学生', TEACHER:'教师', ADMIN:'管理员'}[user.role] }}</p>
      <button :disabled="busy" @click="signOut">退出</button>
      <section>
        <h2>{{user.role === 'TEACHER' ? '我的课程' : '课程检索'}}</h2>
        <form @submit.prevent="search()">
          <label>课程关键词 <input v-model.trim="query" maxlength="120"></label>
          <button :disabled="busy">搜索</button>
        </form>
        <button v-if="user.role === 'TEACHER'" :disabled="busy" @click.stop="editContent('/courses')">新建课程</button>
        <p v-if="!courses.length">当前页没有课程。</p>
        <ul>
          <li v-for="item in courses" :key="item.id">
            <button :disabled="busy" @click="editor = null; openCourse(item.id)">{{item.title}}</button>
            <span v-if="user.role !== 'STUDENT'"> {{stateLabel(item.state)}}</span>
          </li>
        </ul>
        <button :disabled="busy || page === 1" @click="turnPage(-1)">上一页</button>
        <button :disabled="busy || courses.length < 20" @click="turnPage(1)">下一页</button>
      </section>
      <article v-if="course">
        <h2>{{course.title}}</h2><p>{{course.description}}</p>
        <template v-if="user.role === 'TEACHER'">
          <p>{{stateLabel(course.state)}}</p>
          <div v-if="course.state !== 'ARCHIVED'">
            <button :disabled="busy" @click="editContent('/courses/' + course.id, course)">编辑课程</button>
            <button :disabled="busy" @click="editContent('/courses/' + course.id + '/lessons', null, 'lesson')">新建章节</button>
            <button v-if="course.state === 'DRAFT'" :disabled="busy" @click="changeState('/courses/' + course.id, 'publish')">发布课程</button>
            <button :disabled="busy" @click="changeState('/courses/' + course.id, 'archive')">归档课程</button>
          </div>
        </template>
        <button v-if="user.role === 'STUDENT' && course.resumeLessonId" :disabled="busy"
          @click="activeLesson = course.resumeLessonId; syncProgress()">继续学习</button>
        <bank-panel v-if="user.role !== 'STUDENT'" :key="course.id" :course="course" :user="user" />
        <assessment-panel v-if="user.role !== 'ADMIN'" :key="'assessment-' + course.id" :course="course" :user="user" />
        <classes-panel v-if="user.role !== 'STUDENT'" :key="'classes-' + course.id" :course="course" :user="user" />
        <h3>章节</h3>
        <p v-if="!course.lessons.length">暂无章节。</p>
        <section v-for="lesson in course.lessons" :key="lesson.id">
          <button :disabled="busy" @click="activeLesson = lesson.id; syncProgress()">{{lesson.title}}</button>
          <span v-if="user.role === 'STUDENT'"> {{lesson.progress}}%</span>
          <span v-else> {{stateLabel(lesson.state)}}</span>
          <div v-if="activeLesson === lesson.id">
            <p style="white-space:pre-wrap">{{lesson.body}}</p>
            <div v-if="user.role === 'TEACHER' && course.state !== 'ARCHIVED'">
              <button v-if="lesson.state !== 'ARCHIVED'" :disabled="busy"
                @click="tagging = lesson.id; tagText = lesson.knowledgeIds.join(',')">关联知识点</button>
              <form v-if="tagging === lesson.id" @submit.prevent="saveTags(lesson)">
                <label>知识点编号，逗号分隔 <input v-model="tagText"></label>
                <button :disabled="busy">保存关联</button>
              </form>
              <button :disabled="busy" @click="editContent(lessonPath(lesson), lesson, 'lesson')">编辑章节</button>
              <button v-if="lesson.state !== 'PUBLISHED'" :disabled="busy" @click="changeState(lessonPath(lesson), 'publish')">发布章节</button>
              <button v-if="lesson.state !== 'ARCHIVED'" :disabled="busy" @click="changeState(lessonPath(lesson), 'archive')">归档章节</button>
              <button v-if="lesson.state !== 'ARCHIVED'" :disabled="busy" @click="uploadLesson = lesson.id">上传课件</button>
              <form v-if="uploadLesson === lesson.id" @submit.prevent="uploadResource(lesson)">
                <label>课件标题 <input v-model.trim="uploadTitle" required maxlength="120"></label>
                <label>文件 <input type="file" accept="application/pdf,image/png,image/jpeg" required @change="uploadFile = $event.target.files[0]"></label>
                <button :disabled="busy || !uploadFile">上传到草稿</button>
              </form>
              <button :disabled="busy" @click="editContent(lessonPath(lesson) + '/resources', null, 'resource')">添加资源</button>
            </div>
            <ul>
              <li v-for="resource in lesson.resources" :key="resource.id">
                <a :href="resource.url" target="_blank" rel="noopener noreferrer">{{resource.title}}</a>
                <template v-if="user.role !== 'STUDENT'"> {{stateLabel(resource.state)}}</template>
                <template v-if="user.role === 'TEACHER' && course.state !== 'ARCHIVED'">
                  <button :disabled="busy" @click="editContent(resourcePath(lesson, resource), resource, resource.file_name ? 'upload' : 'resource')">编辑资源</button>
                  <button v-if="resource.state !== 'PUBLISHED'" :disabled="busy" @click="changeState(resourcePath(lesson, resource), 'publish')">发布资源</button>
                  <button v-if="resource.state !== 'ARCHIVED'" :disabled="busy" @click="changeState(resourcePath(lesson, resource), 'archive')">归档资源</button>
                </template>
              </li>
            </ul>
            <form v-if="user.role === 'STUDENT'" @submit.prevent="saveProgress">
              <label>学习进度（%） <input type="number" v-model.number="progress" min="0" max="100" required></label>
              <button :disabled="busy">保存进度</button>
            </form>
          </div>
        </section>
      </article>
      <form v-if="editor" @submit.prevent="saveContent">
        <h2>{{editor.method === 'POST' ? '新建' : '编辑'}}{{ {course:'课程', lesson:'章节', resource:'资源', upload:'课件'}[editor.kind] }}</h2>
        <p><label>标题 <input v-model.trim="editor.title" maxlength="120" required></label></p>
        <p v-if="editor.kind === 'resource'"><label>HTTPS 链接 <input type="url" v-model.trim="editor.url" required></label></p>
        <p v-else-if="editor.kind !== 'upload'"><label>{{editor.kind === 'lesson' ? '正文' : '课程说明'}} <textarea v-model="editor.description" maxlength="12000"></textarea></label></p>
        <button :disabled="busy">保存</button>
        <button type="button" :disabled="busy" @click="editor = null">取消</button>
      </form>

      <mastery-panel v-if="user.role === 'STUDENT'" :course="course" :user="user" />
      <learner-panel v-if="user.role === 'STUDENT'"  :course="course" :lesson-id="activeLesson" :user="user" @open-course="openCourse" />
      <operations-panel v-if="user.role === 'ADMIN'" :user="user" />
      <notifications-panel :user="user" />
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
