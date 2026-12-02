export const masteryPanel = {
  props: ['user', 'course'],
  data: () => ({ mastery: null, cards: [], exercise: null, selection: [], outcome: null, error: '', busy: false }),
  mounted() { this.refresh() },
  watch: { course() { this.refreshMastery() } },
  methods: {
    async api(path, method = 'GET', data) {
      const response = await fetch('/api/v1' + path, {
        method, headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': this.user.csrfToken },
        body: data === undefined ? undefined : JSON.stringify(data),
      })
      if (!response.ok) throw Error(response.status === 422 ? '此错题暂无可用的同知识点新题。' : '操作失败（' + response.status + '）')
      return response.json()
    },
    async refreshMastery() {
      this.mastery = null
      if (!this.course?.id) return
      try { this.mastery = await this.api('/courses/' + this.course.id + '/mastery') }
      catch (error) { this.error = error.message }
    },
    async refresh() {
      try {
        this.cards = await this.api('/review/due')
        await this.refreshMastery()
      } catch (error) { this.error = error.message }
    },
    async start(card, transfer) {
      this.busy = true; this.error = ''; this.outcome = null; this.exercise = null; this.selection = []
      try { this.exercise = await this.api('/review/cards/' + card.versionId + '/start?transfer=' + transfer, 'POST') }
      catch (error) { this.error = error.message }
      finally { this.busy = false }
    },
    async grade() {
      this.busy = true; this.error = ''
      try {
        this.outcome = await this.api('/review/attempts/' + this.exercise.attemptId + '/answer', 'POST',
          { selection: this.selection })
        this.exercise = null
        await this.refresh()
      } catch (error) { this.error = error.message }
      finally { this.busy = false }
    },
    percent(p) { return Math.round(p * 100) + '%' },
  },
  template: `<section>
    <h2>掌握度与复习</h2>
    <p role="status">{{error}}</p>
    <button type="button" :disabled="busy" @click="refresh">刷新复习和掌握度</button>
    <section v-if="mastery">
      <h3>{{course.title}} · 知识点掌握度</h3>
      <ul><li v-for="point in mastery.points" :key="point.id">
        {{point.name}} · {{point.evidence ? percent(point.probability) : '证据不足'}}
        · 作答证据 {{point.evidence}} · 学习曝光 {{point.exposures}}
      </li></ul>
      <details v-if="mastery.history.length"><summary>掌握度变化记录</summary>
        <ul><li v-for="change in mastery.history" :key="change.point_id + change.event_key">
          {{change.name}} · {{change.correct ? '答对' : '答错'}} · {{percent(change.before_probability)}} → {{percent(change.after_probability)}}
          · {{change.model_version}} · {{change.created_at}}
        </li></ul>
      </details>
    </section>
    <h3>今日到期错题</h3>
    <p v-if="!cards.length">暂无到期复习。</p>
    <ul><li v-for="card in cards" :key="card.versionId">
      {{card.stem}} · {{card.course}}
      <button :disabled="busy" @click="start(card, false)">复习原题</button>
      <button :disabled="busy" @click="start(card, true)">做同知识点新题</button>
    </li></ul>
    <form v-if="exercise" @submit.prevent="grade">
      <fieldset><legend>{{exercise.stem}} {{exercise.transfer ? '（同知识点新题）' : ''}}</legend>
        <label v-for="(option,index) in exercise.options" :key="index" style="display:block">
          <input v-if="exercise.type === 'MULTIPLE'" type="checkbox" :value="index" v-model="selection">
          <input v-else type="radio" name="review-selection" :checked="selection[0] === index" @change="selection = [index]">
          {{option}}
        </label>
      </fieldset>
      <button :disabled="busy || !selection.length">提交复习</button>
    </form>
    <section v-if="outcome">
      <h3>{{outcome.correct ? '回答正确' : '需要再巩固'}}</h3>
      <p>正确选项 {{outcome.answer.map(index => index + 1).join('、')}}</p>
      <p>{{outcome.explanation}}</p>
      <p>下次复习时间 {{outcome.dueAt}}</p>
    </section>
  </section>`,
}
