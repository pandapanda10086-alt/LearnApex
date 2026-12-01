export const operationsPanel = {
  props: ['user'],
  data: () => ({ file: null, batch: null, audit: [], message: '', busy: false }),
  methods: {
    async request(path, method, body) {
      this.busy = true
      this.message = ''
      try {
        const response = await fetch('/api/v1/admin' + path, { method, headers: {
          'Content-Type': body ? 'text/csv' : 'application/json', 'X-CSRF-Token': this.user.csrfToken,
        }, body })
        if (!response.ok) throw Error('操作失败（' + response.status + '）')
        return await response.json()
      } catch (error) { this.message = error.message; return null }
      finally { this.busy = false }
    },
    async train() {
      const result = await this.request('/recommendations/train', 'POST')
      if (result) this.message = '训练 ' + (result.state === 'READY' ? '成功' : '失败') + ' · ' + result.inputDigest
    },
    async preview() { this.batch = await this.request('/imports/preview', 'POST', this.file) },
    async commit() {
      const result = await this.request('/imports/' + this.batch.id + '/commit', 'POST')
      if (result) { this.batch = result; this.message = '已导入 ' + result.imported + ' 条草稿资源。' }
    },
    async loadAudit() { this.audit = await this.request('/imports', 'GET') ?? [] },
  },
  template: `<section>
    <h2>推荐训练与资源导入</h2>
    <p role="status">{{message}}</p>
    <button :disabled="busy" @click="train">运行推荐训练</button>
    <form @submit.prevent="preview">
      <label>授权资源 CSV <input type="file" accept=".csv,text/csv" required @change="file = $event.target.files[0]; batch = null"></label>
      <button :disabled="busy || !file">预检</button>
    </form>
    <section v-if="batch">
      <p>批次 {{batch.id}} · 有效行 {{batch.validRows}}</p>
      <ul><li v-for="error in batch.errors" :key="error.line">第 {{error.line}} 行 {{error.message}}</li></ul>
      <button v-if="batch.state === 'PREVIEW'" :disabled="busy" @click="commit">提交导入</button>
    </section>
    <button :disabled="busy" @click="loadAudit">查看导入审计</button>
    <ul><li v-for="item in audit" :key="item.id">{{item.id}} · {{item.state}} · {{item.created_at}} · {{item.imported_count ?? 0}} 条</li></ul>
  </section>`,
}
