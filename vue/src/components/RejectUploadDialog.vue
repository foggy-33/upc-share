<template>
  <dialog ref="dialog" class="review-dialog" aria-labelledby="reject-title" @cancel="cancel">
    <form @submit.prevent="submit">
      <h2 id="reject-title">拒绝上传</h2>
      <p class="filename">{{ item?.original_name || item?.id }}</p>
      <label for="reject-reason">拒绝理由（上传者可见）</label>
      <textarea id="reject-reason" v-model="reason" rows="4" required maxlength="500"
        :disabled="busy" placeholder="例如：附件无法打开，请检查后重新上传。" autofocus />
      <p v-if="error" class="problem" role="alert">{{ error }}</p>
      <div class="actions">
        <button type="button" :disabled="busy" @click="dialog.close()">取消</button>
        <button type="submit" class="submit" :disabled="busy || !reason.trim()">
          {{ busy ? '提交中…' : '确认拒绝' }}
        </button>
      </div>
    </form>
  </dialog>
</template>

<script setup>
import { ref } from 'vue'

const props = defineProps({ onReject: { type: Function, required: true } })
const dialog = ref(null)
const item = ref(null)
const reason = ref('')
const error = ref('')
const busy = ref(false)

function open(file) {
  if (!dialog.value || dialog.value.open) return
  item.value = file
  reason.value = ''
  error.value = ''
  dialog.value.showModal()
}

function cancel(event) {
  if (busy.value) event.preventDefault()
}

async function submit() {
  const text = reason.value.trim()
  if (!item.value || !text || text.length > 500 || busy.value) return
  busy.value = true
  error.value = ''
  try {
    await props.onReject(item.value, text)
    dialog.value.close()
  } catch (e) {
    error.value = e.message || '提交失败，请重试'
  } finally {
    busy.value = false
  }
}

defineExpose({ open })
</script>

<style scoped>
.review-dialog { margin: auto; width: min(460px, calc(100vw - 32px)); padding: 22px; border: 1px solid var(--border); border-radius: 16px; background: var(--surface); color: var(--text-primary); box-shadow: var(--shadow-lg); }
.review-dialog::backdrop { background: rgba(25, 27, 33, .55); }
form { display: grid; gap: 12px; }
h2 { margin: 0; font-size: 1.2rem; }
.filename, .problem { margin: 0; overflow-wrap: anywhere; }
.filename { color: var(--text-secondary); }
.problem { color: var(--text-primary); font-weight: 650; }
label { font-weight: 650; }
textarea { width: 100%; border: 1px solid var(--border-hover, var(--border)); border-radius: 9px; padding: 10px; background: var(--bg); color: var(--text-primary); font: inherit; resize: vertical; }
.actions { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 10px; }
button { color: var(--text-primary); background: var(--bg); border: 1px solid var(--border); min-height: 42px; padding: 8px 14px; border-radius: 9px; }
button.submit { background: #b42318; color: white; }
button:disabled { opacity: .55; cursor: not-allowed; }
</style>
