export const notificationsPanel = {
  props: ['user'],
  data: () => ({ items: [], message: '' }),
  mounted() { this.load() },
  methods: {
    async load() {
      try {
        const response = await fetch('/api/v1/notifications')
        if (!response.ok) throw Error()
        this.items = await response.json()
      } catch { this.message = '通知暂时无法读取。' }
    },
    async mark(id) {
      try {
        const response = await fetch('/api/v1/notifications/' + id + '/read', {
          method: 'PUT', headers: { 'X-CSRF-Token': this.user.csrfToken },
        })
        if (!response.ok) throw Error()
        await this.load()
      } catch { this.message = '无法标记为已读。' }
    },
  },
  template: `<details><summary>站内通知（{{items.filter(item => !item.read_at).length}} 条未读）</summary>
    <p role="status">{{message}}</p><button type="button" @click="load">刷新通知</button>
    <ul><li v-for="item in items" :key="item.id">{{item.title}}
      <button v-if="!item.read_at" type="button" @click="mark(item.id)">标记已读</button>
    </li></ul>
  </details>`,
}
