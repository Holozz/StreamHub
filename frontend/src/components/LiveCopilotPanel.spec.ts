import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { copilotApi } from '@/api/copilot'
import LiveCopilotPanel from './LiveCopilotPanel.vue'

vi.mock('@/api/copilot', () => ({
  copilotApi: { session: vi.fn(), ask: vi.fn() },
}))

describe('LiveCopilotPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(copilotApi.session).mockResolvedValue({ sessionId: '501' })
    vi.mocked(copilotApi.ask).mockResolvedValue({
      answer: '观众正在讨论缓存。', status: 'ok', trace_id: 'trace', results: [],
      citations: [{ evidence_id: 'e', event_id: '4', source_type: 'danmaku', start_ms: 2000 }],
    })
  })

  it('keeps follow-ups in the same conversation and starts a fresh one for a new session', async () => {
    const wrapper = mount(LiveCopilotPanel, { props: { roomId: 42, roomStatus: 'LIVE' } })
    await flushPromises()
    async function ask(question: string) {
      await wrapper.get('textarea').setValue(question)
      await wrapper.get('form').trigger('submit')
      await flushPromises()
    }

    await ask('分析最近三分钟弹幕话题')
    expect(wrapper.text()).toContain('弹幕 #4 · 第 2 秒')
    await ask('刚才提到的第一个话题是什么？')
    const first = vi.mocked(copilotApi.ask).mock.calls[0]
    expect(vi.mocked(copilotApi.ask).mock.calls[1].slice(0, 3)).toEqual(first.slice(0, 3))

    vi.mocked(copilotApi.session).mockResolvedValue({ sessionId: '502' })
    await wrapper.setProps({ roomStatus: 'OFFLINE' })
    await flushPromises()
    expect(wrapper.text()).not.toContain('弹幕 #4')
    await ask('分析新场次弹幕')
    const next = vi.mocked(copilotApi.ask).mock.calls[2]
    expect(next[1]).toBe('502')
    expect(next[2]).not.toBe(first[2])
    wrapper.unmount()
  })
})
