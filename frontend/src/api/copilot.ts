import http, { ApiError, request } from './client'

export interface CopilotCitation {
  evidence_id: string
  source_type: 'danmaku' | 'transcript'
  event_id: string
  start_ms: number
}

export interface CopilotReply {
  answer: string
  status: 'ok' | 'partial' | 'empty' | 'clarify' | 'refused' | 'failed' | 'unavailable' | 'skipped' | 'cancelled'
  trace_id: string
  citations: CopilotCitation[]
  results: Array<{
    typed_output: { capability: 'draft'; candidates: Array<{ id: string; text: string }> }
      | { capability: 'analysis' | 'qa' }
      | null
  }>
}

export const copilotApi = {
  session: (roomId: number, signal: AbortSignal) =>
    request<{ sessionId: string | null }>({
      method: 'GET', url: `/v1/live/rooms/${roomId}/copilot/session`, signal,
    }),
  async ask(roomId: number, sessionId: string, conversationId: string, message: string, signal: AbortSignal) {
    const { data } = await http.post<CopilotReply>('/v1/live/chat', {
      room_id: String(roomId),
      live_session_ids: [sessionId],
      conversation_id: conversationId,
      source_types: ['danmaku'],
      message,
    }, { signal, timeout: 60_000 })
    if (typeof data?.answer !== 'string' || !Array.isArray(data.citations) || !Array.isArray(data.results)) {
      throw new ApiError('直播助手返回了无法读取的结果', 'COPILOT-INVALID-REPLY', 502)
    }
    return data
  },
}
