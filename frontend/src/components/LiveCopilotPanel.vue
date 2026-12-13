<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { NButton, NInput, NTag } from 'naive-ui'
import { ApiError } from '@/api/client'
import { copilotApi, type CopilotReply } from '@/api/copilot'

const props = defineProps<{ roomId: number; roomStatus: string }>()
const sessionId = ref<string | null>(null)
const available = ref(false)
const busy = ref(false)
const question = ref('')
const history = ref<Array<{ question: string; response: CopilotReply }>>([])
const error = ref('')
const log = ref<HTMLElement | null>(null)
const presets = ['分析最近三分钟弹幕话题', '总结最近五分钟的观众反馈', '写两条邀请观众分享观点的互动弹幕']
const statusLabel: Record<CopilotReply['status'], string> = {
  ok: '已完成', partial: '部分完成', empty: '暂无记录', clarify: '需要补充', refused: '无法访问',
  failed: '处理失败', unavailable: '暂不可用', skipped: '未执行', cancelled: '已取消',
}
let conversationId = newConversationId()
let pending: globalThis.AbortController | undefined

function newConversationId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
}

function resetConversation() {
  conversationId = newConversationId()
  history.value = []
  error.value = ''
}

async function updateSession(signal: globalThis.AbortSignal) {
  const { sessionId: latest } = await copilotApi.session(props.roomId, signal)
  signal.throwIfAborted()
  if (latest !== sessionId.value) {
    sessionId.value = latest
    resetConversation()
  }
  available.value = true
  return latest
}

async function reload() {
  pending?.abort()
  const controller = pending = new window.AbortController()
  busy.value = true
  error.value = ''
  try {
    await updateSession(controller.signal)
  } catch (err) {
    if (controller.signal.aborted) return
    if (err instanceof ApiError && [403, 404].includes(err.status)) {
      available.value = false
      return
    }
    error.value = '暂时无法获取场次，请重试。'
  } finally {
    if (pending === controller) busy.value = false
  }
}

async function send() {
  const text = question.value.trim()
  if (!text || busy.value) return
  const previous = sessionId.value
  const controller = pending = new window.AbortController()
  busy.value = true
  error.value = ''
  try {
    const latest = await updateSession(controller.signal)
    if (!latest || latest !== previous) {
      error.value = '直播场次已变化。请按当前场次确认问题后再发送。'
      return
    }
    const response = await copilotApi.ask(props.roomId, latest, conversationId, text, controller.signal)
    if (controller.signal.aborted) return
    history.value.push({ question: text, response })
    question.value = ''
    await nextTick()
    if (log.value) log.value.scrollTop = log.value.scrollHeight
  } catch {
    if (!controller.signal.aborted) error.value = '请求未完成，请确认登录和直播助手服务后重试。'
  } finally {
    if (pending === controller) busy.value = false
  }
}

async function copyCandidate(text: string) {
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    error.value = '复制失败，可以选中草稿手动复制。'
  }
}

watch(() => props.roomStatus, reload, { immediate: true })
onBeforeUnmount(() => pending?.abort())
</script>

<template>
  <section v-if="available || error" class="copilot surface" aria-label="直播助手">
    <div class="copilot-head">
      <div>
        <h2>直播助手</h2>
        <p class="muted">{{ sessionId ? `最近场次 #${sessionId} · 弹幕` : '开播后即可分析本场弹幕。' }}</p>
      </div>
      <NButton v-if="sessionId" secondary size="small" :disabled="busy" @click="resetConversation">新对话</NButton>
    </div>
    <div v-if="sessionId" class="copilot-body">
      <div v-if="!history.length" class="copilot-presets">
        <NButton
          v-for="preset in presets" :key="preset" secondary size="small" :disabled="busy"
          @click="question = preset"
        >
          {{ preset }}
        </NButton>
      </div>
      <div v-else ref="log" class="copilot-log" role="log" aria-live="polite">
        <article v-for="(turn, index) in history" :key="index">
          <p class="copilot-question">{{ turn.question }}</p>
          <div class="copilot-answer">
            <NTag size="small" :type="turn.response.status === 'ok' ? 'success' : 'default'">{{ statusLabel[turn.response.status] }}</NTag>
            <p>{{ turn.response.answer }}</p>
            <template v-for="(result, resultIndex) in turn.response.results" :key="resultIndex">
              <div v-if="result.typed_output?.capability === 'draft'" class="copilot-candidates">
                <div v-for="candidate in result.typed_output.candidates" :key="candidate.id">
                  <span>{{ candidate.text }}</span>
                  <NButton secondary size="tiny" @click="copyCandidate(candidate.text)">复制</NButton>
                </div>
              </div>
            </template>
            <ul v-if="turn.response.citations.length" class="copilot-citations" aria-label="证据引用">
              <li v-for="(citation, i) in turn.response.citations" :key="`${citation.evidence_id}-${i}`">
                {{ citation.source_type === 'danmaku' ? '弹幕' : '转写' }} #{{ citation.event_id }} · 第 {{ Math.floor(citation.start_ms / 1000) }} 秒
              </li>
            </ul>
          </div>
        </article>
      </div>
      <form class="copilot-form" @submit.prevent="send">
        <NInput
          v-model:value="question" type="textarea" :autosize="{ minRows: 2, maxRows: 5 }"
          :maxlength="4000" :disabled="busy" aria-label="向直播助手提问"
          placeholder="例如：刚才提到的第一个话题是什么？"
        />
        <NButton attr-type="submit" type="primary" :loading="busy" :disabled="!question.trim() || busy">发送</NButton>
      </form>
    </div>
    <p v-if="error" class="copilot-error" role="alert">
      {{ error }}
      <NButton v-if="!available" text :disabled="busy" @click="reload">重试</NButton>
    </p>
  </section>
</template>

<style scoped>
.copilot { margin: 24px 0; padding: clamp(16px, 3vw, 24px); display: grid; gap: 16px; }
.copilot-head, .copilot-form, .copilot-candidates > div { display: flex; gap: 12px; justify-content: space-between; align-items: start; }
.copilot-head h2, .copilot-head p { margin: 0; }
.copilot-head p { margin-top: 4px; }
.copilot-body, .copilot-log, .copilot-candidates { display: grid; gap: 12px; }
.copilot-presets { display: flex; flex-wrap: wrap; gap: 8px; }
.copilot-log { min-width: 0; max-height: 420px; overflow: auto; }
.copilot-question { font-weight: 600; margin: 0 0 8px; overflow-wrap: anywhere; }
.copilot-answer { border: 1px solid var(--sh-border); border-radius: 12px; padding: 12px; }
.copilot-answer p { white-space: pre-wrap; overflow-wrap: anywhere; }
.copilot-citations { font-size: 12px; color: var(--sh-muted); padding-left: 20px; }
.copilot-error { color: var(--sh-muted); margin: 0; }
@media (max-width: 580px) { .copilot-form { flex-direction: column; align-items: stretch; } }
</style>
