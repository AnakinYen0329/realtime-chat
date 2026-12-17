import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import App from './App'
import { formatTime, isReadByOthers, mergeMessages, previewText, type Member, type Message } from './api'

describe('App', () => {
  it('shows login form when not authenticated', async () => {
    // No cookie session: /api/me and refresh both 401.
    vi.stubGlobal('fetch', vi.fn(async () => ({
      ok: false, status: 401, json: async () => ({ message: '請先登入' }),
    })))
    render(<App />)
    expect(await screen.findByRole('heading', { name: '即時聊天' })).toBeInTheDocument()
    expect(screen.getByLabelText(/帳號/)).toBeInTheDocument()
    expect(screen.getByLabelText(/密碼/)).toBeInTheDocument()
  })

  it('switches to register form with email field', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({
      ok: false, status: 401, json: async () => ({ message: '請先登入' }),
    })))
    render(<App />)
    ;(await screen.findAllByRole('button', { name: '註冊' }))[0].click()
    expect(await screen.findByLabelText(/Email/)).toBeInTheDocument()
  })
})

describe('formatTime', () => {
  it('formats today as HH:mm', () => {
    const now = new Date()
    now.setHours(9, 5, 0, 0)
    expect(formatTime(now.toISOString())).toMatch(/09:05/)
  })
  it('formats other days as date', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-17T10:00:00'))
    expect(formatTime('2026-12-01T10:00:00')).toMatch(/12/)
    vi.useRealTimers()
  })
})

const msg = (id: number, extra: Partial<Message> = {}): Message => ({
  id, roomId: 1, senderId: 1, senderUsername: 'alice', senderDisplayName: 'Alice',
  type: 'TEXT', content: `m${id}`, imageUrl: null, clientMessageId: null,
  deleted: false, createdAt: '2026-12-17T10:00:00Z', editedAt: null,
  replyToId: null, replyToSender: null, replyToPreview: null, reactions: [], ...extra,
})

describe('mergeMessages', () => {
  it('dedupes by id and applies edits/deletes', () => {
    const merged = mergeMessages([msg(1), msg(2)], [msg(2, { content: 'edited' }), msg(3)])
    expect(merged.map(m => m.id)).toEqual([1, 2, 3])
    expect(merged[1].content).toBe('edited')
    const deleted = mergeMessages(merged, [msg(2, { deleted: true, content: '' })])
    expect(deleted[1].deleted).toBe(true)
  })
})

describe('isReadByOthers / previewText', () => {
  const members: Member[] = [
    { id: 1, username: 'alice', displayName: 'Alice', online: true, role: 'MEMBER', lastReadMessageId: 5 },
    { id: 2, username: 'bob', displayName: 'Bob', online: false, role: 'MEMBER', lastReadMessageId: 3 },
  ]
  it('read receipt needs another member past the message', () => {
    expect(isReadByOthers(msg(3), members, 1)).toBe(true)
    expect(isReadByOthers(msg(4), members, 1)).toBe(false)
  })
  it('preview handles image and deleted', () => {
    expect(previewText(null)).toBe('尚無訊息')
    expect(previewText(msg(1, { type: 'IMAGE', content: '' }))).toContain('相片')
    expect(previewText(msg(1, { deleted: true, content: '' }))).toBe('訊息已刪除')
  })
})
