<template>
  <div ref="root" class="review-notifications" @keydown.esc.stop="close">
    <button ref="trigger" type="button" class="bell" :aria-label="unread ? '通知，' + unread + ' 条未读' : '通知'"
      aria-controls="upload-notifications" :aria-expanded="open" @click="toggle">
      <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M18 8a6 6 0 1 0-12 0c0 6-2 7-2 9h16c0-2-2-3-2-9M10 21h4"/></svg>
      <span v-if="unread" class="badge" aria-hidden="true">{{ unread > 99 ? '99+' : unread }}</span>
    </button>
    <section v-if="open" id="upload-notifications" class="notification-panel" aria-labelledby="upload-notification-title">
      <div class="panel-heading">
        <h2 id="upload-notification-title">上传审核通知</h2>
        <button class="control" type="button" @click="close">关闭</button>
      </div>
      <p v-if="noticeError" role="alert">{{ noticeError }} <button type="button" class="control" @click="refresh(true)">重试</button></p>
      <p v-else-if="loading && !items.length" role="status">正在加载…</p>
      <p v-else-if="!items.length">暂无上传审核通知</p>
      <ul v-if="items.length">
        <li v-for="item in items" :key="item.id" :class="{ unread: !item.is_read }">
          <div class="notification-heading">
            <strong>{{ item.status === 'rejected' ? '上传未通过' : '上传审核通过' }}</strong>
            <button v-if="!item.is_read" type="button" class="control" :disabled="pending.has(item.id)" @click="markRead(item.id)">标为已读</button>
          </div>
          <p class="item-file">{{ item.filename }}</p>
          <p v-if="item.status === 'rejected'" class="reason">原因：{{ item.reason }}</p>
          <time v-if="item.created_at">{{ formatTime(item.created_at) }}</time>
        </li>
      </ul>
      <button v-if="nextBefore" type="button" class="control older" :disabled="loadingOlder" @click="loadOlder">{{ loadingOlder ? '加载中…' : '加载更早的通知' }}</button>
    </section>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { api } from '../api/http'
import { currentUser } from '../authState'

const open = ref(false)
const unread = ref(0)
const items = ref([])
const loading = ref(false)
const nextBefore = ref(null)
const loadingOlder = ref(false)
const noticeError = ref('')
const root = ref(null)
const trigger = ref(null)
const pending = ref(new Set())
let timer
let generation = 0
let markRevision = 0
let disposed = false

async function refresh(reportError = false) {
  if (!currentUser.logged_in || loading.value) return
  const session = generation
  const revision = markRevision
  loading.value = true
  if (reportError) noticeError.value = ''
  try {
    const data = await api('/api/notifications', { cache: 'no-store' })
    if (disposed || session !== generation || revision !== markRevision) return
    const latest = Array.isArray(data.items) ? data.items : []
    if (!items.value.length || !latest.length || !data.next_before) {
      items.value = latest
      nextBefore.value = data.next_before || null
    } else {
      const seen = new Set(latest.map(item => item.id))
      const older = items.value.filter(item => item.id < latest.at(-1).id && !seen.has(item.id))
      items.value = [...latest, ...older]
      if (!older.length) nextBefore.value = data.next_before
    }
    unread.value = Math.max(0, Number(data.unread_count) || 0)
  } catch (e) {
    if (!disposed && session === generation && (reportError || open.value)) {
      noticeError.value = e.status === 401 ? '请重新登录后查看通知。' : '通知加载失败。'
    }
  } finally {
    if (!disposed && session === generation) loading.value = false
  }
}

async function loadOlder() {
  if (!nextBefore.value || loadingOlder.value) return
  const session = generation
  const before = nextBefore.value
  loadingOlder.value = true
  noticeError.value = ''
  try {
    const data = await api('/api/notifications?before=' + encodeURIComponent(before), { cache: 'no-store' })
    if (disposed || session !== generation) return
    const seen = new Set(items.value.map(item => item.id))
    const older = Array.isArray(data.items) ? data.items : []
    items.value = [...items.value, ...older.filter(item => !seen.has(item.id))]
    nextBefore.value = data.next_before || null
  } catch {
    if (!disposed && session === generation) noticeError.value = '更早的通知加载失败，请点击下方按钮重试。'
  } finally {
    if (!disposed && session === generation) loadingOlder.value = false
  }
}

async function markRead(id) {
  if (pending.value.has(id)) return
  pending.value.add(id)
  const session = generation
  noticeError.value = ''
  try {
    await api('/api/notifications/' + encodeURIComponent(id) + '/read', { method: 'POST' })
    if (disposed || session !== generation) return
    ++markRevision
    if (items.value.some(item => item.id === id && !item.is_read)) {
      items.value = items.value.map(item => item.id === id ? { ...item, is_read: true } : item)
      unread.value = Math.max(0, unread.value - 1)
    }
  } catch {
    if (!disposed && session === generation) noticeError.value = '标为已读失败，请稍后重试。'
  } finally {
    if (!disposed && session === generation) pending.value.delete(id)
  }
}

function formatTime(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? String(value).replace('T', ' ') : date.toLocaleString('zh-CN', { hour12: false })
}
function close(restoreFocus = true) {
  if (!open.value) return
  open.value = false
  if (restoreFocus) trigger.value?.focus()
}
function toggle() {
  if (open.value) close()
  else {
    open.value = true
    refresh(true)
  }
}
function outside(event) {
  if (open.value && !root.value?.contains(event.target)) close(false)
}

watch(() => [currentUser.uid, currentUser.logged_in], () => {
  ++generation
  items.value = []
  unread.value = 0
  loading.value = false
  noticeError.value = ''
  pending.value.clear()
  nextBefore.value = null
  loadingOlder.value = false
  close(false)
  refresh()
})

onMounted(() => {
  refresh()
  timer = window.setInterval(() => { if (!document.hidden) refresh() }, 90000)
  document.addEventListener('pointerdown', outside)
})
onUnmounted(() => {
  disposed = true
  window.clearInterval(timer)
  document.removeEventListener('pointerdown', outside)
})
</script>

<style scoped>
.review-notifications { position: relative; flex: none; }
.bell { position: relative; display: grid; place-items: center; width: 40px; height: 40px; border: 1px solid var(--border); border-radius: 11px; background: var(--surface); color: var(--text-primary); }
.bell svg { width: 21px; height: 21px; fill: none; stroke: currentColor; stroke-width: 1.65; stroke-linecap: round; stroke-linejoin: round; }
.badge { position: absolute; top: 1px; right: 1px; padding: 0 4px; border-radius: 11px; background: #b42318; color: #fff; font-size: 11px; font-weight: 750; }
.notification-panel { position: absolute; z-index: 2; right: 0; top: calc(100% + 8px); width: min(360px, calc(100vw - 24px)); max-height: min(70dvh, 500px); overflow: auto; padding: 14px; border: 1px solid var(--border); border-radius: 14px; background: var(--surface); color: var(--text-primary); box-shadow: var(--shadow-lg); }
.panel-heading, .notification-heading { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 6px; }
h2 { margin: 0; font-size: 1rem; }
ul { margin: 10px 0 0; list-style: none; padding: 0; display: grid; gap: 8px; }
li { padding: 9px; border: 1px solid var(--border); border-radius: 8px; overflow-wrap: anywhere; }
li.unread { border-inline-start: 3px solid var(--accent); background: var(--accent-light); }
p { margin: 8px 0; overflow-wrap: anywhere; }
.item-file { font-weight: 600; }
.reason { white-space: pre-wrap; }
time { color: var(--text-secondary); font-size: .82rem; }
.control { min-height: 34px; padding: 4px 7px; border-radius: 6px; color: var(--text-primary); background: var(--bg); border: 1px solid var(--border); }
.older { margin-top: 10px; }
@media (max-width: 768px) { .bell { width: 44px; height: 44px; } }
</style>
