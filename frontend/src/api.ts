export interface User { id: number; username: string; displayName: string; online: boolean }
export interface Member extends User { role: 'OWNER' | 'MEMBER'; lastReadMessageId: number }
export interface Reaction { emoji: string; count: number; reactedByMe: boolean }
export interface Message {
  id: number; roomId: number; senderId: number; senderUsername: string
  senderDisplayName: string; type: 'TEXT' | 'IMAGE'; content: string
  imageUrl: string | null; clientMessageId: string | null; deleted: boolean
  createdAt: string; editedAt: string | null; event?: string
  replyToId: number | null; replyToSender: string | null; replyToPreview: string | null
  reactions: Reaction[]
}
export const REACTION_EMOJIS = ['👍', '❤️', '😂', '😮', '😢', '🔥']
export interface Room {
  id: number; name: string; type: 'DIRECT' | 'GROUP'; members: Member[]
  lastMessage: Message | null; unreadCount: number; createdAt: string
  inboxStatus: 'ACCEPTED' | 'REQUEST' | 'DECLINED'
}
export interface MessagePage { messages: Message[]; nextBeforeId: number | null; hasMore: boolean }
export interface Friend { friendshipId: number; user: User; status: string; direction: string }
export interface Friends { friends: Friend[]; incoming: Friend[]; outgoing: Friend[] }

// Auth lives in httpOnly cookies (access + rotating refresh); JS never sees
// or stores a token. On 401 we refresh once (rotation) and retry the request.
let refreshing: Promise<boolean> | null = null
export function refreshSession(): Promise<boolean> {
  refreshing ??= fetch('/api/auth/refresh', { method: 'POST', credentials: 'include' })
    .then(r => r.ok)
    .catch(() => false)
    .finally(() => { refreshing = null })
  return refreshing
}

async function request<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const res = await fetch(path, {
    ...init,
    credentials: 'include',
    headers: { 'Content-Type': 'application/json', ...init.headers },
  })
  if (res.status === 401 && retry && !path.startsWith('/api/auth/')
      && await refreshSession()) {
    return request<T>(path, init, false)
  }
  if (!res.ok) {
    const body = await res.json().catch(() => null)
    throw new Error(body?.message ?? `請求失敗（${res.status}）`)
  }
  if (res.status === 204) return undefined as T
  return res.json() as Promise<T>
}

export const api = {
  register: (username: string, email: string, password: string) =>
    request<{ user: User }>('/api/auth/register', {
      method: 'POST', body: JSON.stringify({ username, email, password }),
    }),
  login: (username: string, password: string) =>
    request<{ user: User }>('/api/auth/login', {
      method: 'POST', body: JSON.stringify({ username, password }),
    }),
  logout: () => request<void>('/api/auth/logout', { method: 'POST' }),
  me: () => request<User>('/api/me'),
  users: (q = '') => request<User[]>(`/api/users?q=${encodeURIComponent(q)}`),
  friends: () => request<Friends>('/api/friends'),
  friendRequest: (userId: number) =>
    request<Friend>('/api/friends/requests', { method: 'POST', body: JSON.stringify({ userId }) }),
  acceptFriend: (id: number) => request<Friend>(`/api/friends/requests/${id}/accept`, { method: 'POST' }),
  removeFriend: (id: number) => request<void>(`/api/friends/${id}`, { method: 'DELETE' }),
  blocks: () => request<User[]>('/api/blocks'),
  block: (userId: number) => request<void>(`/api/blocks/${userId}`, { method: 'POST' }),
  unblock: (userId: number) => request<void>(`/api/blocks/${userId}`, { method: 'DELETE' }),
  rooms: () => request<Room[]>('/api/rooms'),
  acceptRequest: (roomId: number) => request<Room>(`/api/rooms/${roomId}/accept-request`, { method: 'POST' }),
  declineRequest: (roomId: number) => request<void>(`/api/rooms/${roomId}/decline-request`, { method: 'POST' }),
  direct: (userId: number) =>
    request<Room>('/api/rooms/direct', { method: 'POST', body: JSON.stringify({ userId }) }),
  group: (name: string, memberIds: number[]) =>
    request<Room>('/api/rooms/group', { method: 'POST', body: JSON.stringify({ name, memberIds }) }),
  addMember: (roomId: number, userId: number) =>
    request<Room>(`/api/rooms/${roomId}/members`, { method: 'POST', body: JSON.stringify({ userId }) }),
  renameRoom: (roomId: number, name: string) =>
    request<Room>(`/api/rooms/${roomId}`, { method: 'PATCH', body: JSON.stringify({ name }) }),
  removeMember: (roomId: number, userId: number) =>
    request<Room>(`/api/rooms/${roomId}/members/${userId}`, { method: 'DELETE' }),
  leaveRoom: (roomId: number) => request<void>(`/api/rooms/${roomId}/leave`, { method: 'POST' }),
  history: (roomId: number, beforeId?: number) =>
    request<MessagePage>(`/api/rooms/${roomId}/messages?size=30${beforeId ? `&beforeId=${beforeId}` : ''}`),
  editMessage: (roomId: number, messageId: number, content: string) =>
    request<Message>(`/api/rooms/${roomId}/messages/${messageId}`, {
      method: 'PATCH', body: JSON.stringify({ content }),
    }),
  deleteMessage: (roomId: number, messageId: number) =>
    request<Message>(`/api/rooms/${roomId}/messages/${messageId}`, { method: 'DELETE' }),
  react: (roomId: number, messageId: number, emoji: string) =>
    request<Message>(`/api/rooms/${roomId}/messages/${messageId}/reactions`, {
      method: 'POST', body: JSON.stringify({ emoji }),
    }),
  uploadImage: async (roomId: number, file: File, caption: string, clientMessageId: string, replyToId?: number) => {
    const form = new FormData()
    form.append('file', file)
    if (caption) form.append('caption', caption)
    form.append('clientMessageId', clientMessageId)
    if (replyToId) form.append('replyToId', String(replyToId))
    const res = await fetch(`/api/rooms/${roomId}/messages/image`, {
      method: 'POST', body: form, credentials: 'include',
    })
    if (!res.ok) {
      const body = await res.json().catch(() => null)
      throw new Error(body?.message ?? `上傳失敗（${res.status}）`)
    }
    return res.json() as Promise<Message>
  },
  markRead: (roomId: number) =>
    request(`/api/rooms/${roomId}/read`, { method: 'POST', body: '{}' }),
}

/** Upsert incoming messages by id (handles create/edit/delete + reconnect refetch). */
export function mergeMessages(existing: Message[], incoming: Message[]): Message[] {
  const byId = new Map(existing.map(m => [m.id, m]))
  for (const m of incoming) {
    const prev = byId.get(m.id)
    // Broadcast payloads carry the actor's reactedByMe; keep my own flags.
    const reactions = prev && m.event === 'UPDATED'
      ? (m.reactions ?? []).map(r => ({
          ...r,
          reactedByMe: prev.reactions?.find(p => p.emoji === r.emoji)?.reactedByMe ?? false,
        }))
      : (m.reactions ?? [])
    byId.set(m.id, { ...m, reactions })
  }
  return [...byId.values()].sort((a, b) => a.id - b.id)
}

/** True when at least one other member has read up to this message. */
export function isReadByOthers(msg: Message, members: Member[], meId: number): boolean {
  return members.some(m => m.id !== meId && m.lastReadMessageId >= msg.id)
}

export function formatTime(iso: string): string {
  const d = new Date(iso)
  const today = new Date()
  const sameDay = d.toDateString() === today.toDateString()
  return sameDay
    ? d.toLocaleTimeString('zh-TW', { hour: '2-digit', minute: '2-digit', hour12: false })
    : d.toLocaleDateString('zh-TW', { month: 'numeric', day: 'numeric' })
}

export function previewText(m: Message | null): string {
  if (!m) return '尚無訊息'
  if (m.deleted) return '訊息已刪除'
  if (m.type === 'IMAGE') return m.content ? `相片：${m.content}` : '傳送了一張相片'
  return m.content
}
