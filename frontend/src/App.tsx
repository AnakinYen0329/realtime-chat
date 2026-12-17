import { useCallback, useEffect, useRef, useState } from 'react'
import { Client } from '@stomp/stompjs'
import {
  api, formatTime, isReadByOthers, mergeMessages, previewText, REACTION_EMOJIS, refreshSession,
  type Friend, type Friends, type Message, type Room, type User,
} from './api'

export default function App() {
  const [me, setMe] = useState<User | null>(null)
  const [checking, setChecking] = useState(true)

  useEffect(() => {
    // httpOnly cookie session: ask the server who we are (request() refreshes
    // the access cookie via the rotating refresh token on 401).
    api.me().then(setMe).catch(() => setMe(null)).finally(() => setChecking(false))
  }, [])

  if (checking) return <div className="center">載入中…</div>
  if (!me) return <AuthPage onAuth={setMe} />
  return <ChatPage me={me} onLogout={() => { api.logout().catch(() => {}).finally(() => setMe(null)) }} />
}

function AuthPage({ onAuth }: { onAuth: (u: User) => void }) {
  const [mode, setMode] = useState<'login' | 'register'>('login')
  const [username, setUsername] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  async function submit(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setError('')
    try {
      const res = mode === 'login'
        ? await api.login(username, password)
        : await api.register(username, email, password)
      onAuth(res.user)
    } catch (err) {
      setError(err instanceof Error ? err.message : '發生錯誤')
    } finally { setBusy(false) }
  }

  return (
    <div className="center">
      <form className="auth-card" onSubmit={submit}>
        <h1>即時聊天</h1>
        <div className="tabs">
          <button type="button" className={mode === 'login' ? 'active' : ''} onClick={() => setMode('login')}>登入</button>
          <button type="button" className={mode === 'register' ? 'active' : ''} onClick={() => setMode('register')}>註冊</button>
        </div>
        <label>帳號<input value={username} onChange={e => setUsername(e.target.value)} required autoComplete="username" /></label>
        {mode === 'register' && (
          <label>Email<input type="email" value={email} onChange={e => setEmail(e.target.value)} required autoComplete="email" /></label>
        )}
        <label>密碼<input type="password" value={password} onChange={e => setPassword(e.target.value)} required minLength={8} autoComplete={mode === 'login' ? 'current-password' : 'new-password'} /></label>
        {error && <p className="error">{error}</p>}
        <button className="primary" disabled={busy}>{busy ? '處理中…' : mode === 'login' ? '登入' : '註冊'}</button>
        <p className="hint">示範帳號：demo / demo1234</p>
      </form>
    </div>
  )
}

function Avatar({ name, online }: { name: string; online?: boolean }) {
  return (
    <span className="avatar-wrap">
      <span className="avatar">{name.slice(0, 1).toUpperCase()}</span>
      {online && <span className="presence-dot" />}
    </span>
  )
}

function newClientId(): string {
  return crypto.randomUUID ? crypto.randomUUID()
    : `c-${Date.now()}-${Math.random().toString(36).slice(2)}`
}

interface Pending { clientMessageId: string; roomId: number; content: string; type: string; imageUrl?: string; replyToId?: number }

function ChatPage({ me, onLogout }: { me: User; onLogout: () => void }) {
  const [rooms, setRooms] = useState<Room[]>([])
  const [users, setUsers] = useState<User[]>([])
  const [friends, setFriends] = useState<Friends>({ friends: [], incoming: [], outgoing: [] })
  const [blocked, setBlocked] = useState<User[]>([])
  const [search, setSearch] = useState('')
  const [activeId, setActiveId] = useState<number | null>(null)
  const [messages, setMessages] = useState<Message[]>([])
  const [hasMore, setHasMore] = useState(false)
  const [draft, setDraft] = useState('')
  const [typingUsers, setTypingUsers] = useState<Record<number, string>>({})
  const [readPositions, setReadPositions] = useState<Record<number, number>>({})
  const [connected, setConnected] = useState(false)
  const [showInfo, setShowInfo] = useState(false)
  const [notice, setNotice] = useState('')
  const clientRef = useRef<Client | null>(null)
  const activeIdRef = useRef<number | null>(null)
  activeIdRef.current = activeId
  const bottomRef = useRef<HTMLDivElement>(null)
  const typingTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const lastTypingSent = useRef(0)
  const pendingRef = useRef<Pending[]>([])
  const [pendingCount, setPendingCount] = useState(0)
  const [replyTo, setReplyTo] = useState<Message | null>(null)
  const [reactingId, setReactingId] = useState<number | null>(null)
  const [inboxTab, setInboxTab] = useState<'main' | 'requests'>('main')

  const refreshRooms = useCallback(() => { api.rooms().then(setRooms).catch(() => {}) }, [])
  const refreshUsers = useCallback((q = '') => { api.users(q).then(setUsers).catch(() => {}) }, [])
  const refreshSocial = useCallback(() => {
    api.friends().then(setFriends).catch(() => {})
    api.blocks().then(setBlocked).catch(() => {})
  }, [])
  const flash = useCallback((msg: string) => {
    setNotice(msg); setTimeout(() => setNotice(''), 3000)
  }, [])

  useEffect(() => { refreshRooms(); refreshUsers(); refreshSocial() }, [refreshRooms, refreshUsers, refreshSocial])
  useEffect(() => { bottomRef.current?.scrollIntoView({ behavior: 'smooth' }) }, [messages])

  // Debounced user search.
  useEffect(() => {
    const t = setTimeout(() => refreshUsers(search.trim()), 300)
    return () => clearTimeout(t)
  }, [search, refreshUsers])

  const refetchActive = useCallback(async () => {
    const roomId = activeIdRef.current
    if (roomId == null) return
    try {
      const page = await api.history(roomId)
      setMessages(prev => mergeMessages(prev, page.messages))
      setHasMore(page.hasMore)
      await api.markRead(roomId).catch(() => {})
    } catch { /* room may have been left/removed */ }
  }, [])

  // WebSocket connection with exponential-backoff reconnect; on reconnect we
  // refetch rooms + active history so nothing sent while offline is missed,
  // then flush queued outgoing messages (clientMessageId makes retries safe).
  useEffect(() => {
    const proto = location.protocol === 'https:' ? 'wss' : 'ws'
    const client = new Client({
      brokerURL: `${proto}://${location.host}/ws`,
      // No token in JS: the httpOnly access cookie rides the WS upgrade.
      // Refresh first so a reconnect after access expiry still authenticates.
      beforeConnect: async () => { await refreshSession() },
      reconnectDelay: 1000,
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      onConnect: () => {
        client.reconnectDelay = 1000
        setConnected(true)
        client.subscribe('/topic/presence', () => { refreshUsers(); refreshRooms() })
        refreshRooms(); refreshSocial(); refetchActive()
        const queued = pendingRef.current
        pendingRef.current = []; setPendingCount(0)
        queued.forEach(p => client.publish({
          destination: `/app/rooms/${p.roomId}/send`,
          body: JSON.stringify({ content: p.content, type: p.type, imageUrl: p.imageUrl, clientMessageId: p.clientMessageId, replyToId: p.replyToId ? String(p.replyToId) : undefined }),
        }))
      },
      onDisconnect: () => setConnected(false),
      onWebSocketClose: () => {
        setConnected(false)
        client.reconnectDelay = Math.min(client.reconnectDelay * 2, 30000)
      },
    })
    client.activate()
    clientRef.current = client
    return () => { client.deactivate() }
  }, [refreshRooms, refreshUsers, refreshSocial, refetchActive])

  // Subscribe to the active room's topics (re-runs after reconnect).
  useEffect(() => {
    const client = clientRef.current
    if (!client || !connected || activeId == null) return
    const subs = [
      client.subscribe(`/topic/rooms/${activeId}`, frame => {
        const msg = JSON.parse(frame.body) as Message
        setMessages(prev => mergeMessages(prev, [msg]))
        if (msg.senderId !== me.id && !msg.deleted) api.markRead(activeId).catch(() => {})
        refreshRooms()
      }),
      client.subscribe(`/topic/rooms/${activeId}/typing`, frame => {
        const ev = JSON.parse(frame.body) as { userId: number; username: string; typing: boolean }
        if (ev.userId === me.id) return
        setTypingUsers(prev => {
          const next = { ...prev }
          if (ev.typing) next[ev.userId] = ev.username; else delete next[ev.userId]
          return next
        })
      }),
      client.subscribe(`/topic/rooms/${activeId}/read`, frame => {
        const ev = JSON.parse(frame.body) as { userId: number; lastReadMessageId: number }
        setReadPositions(prev => ({ ...prev, [ev.userId]: ev.lastReadMessageId }))
      }),
      client.subscribe(`/topic/rooms/${activeId}/room`, () => refreshRooms()),
    ]
    return () => subs.forEach(s => s.unsubscribe())
  }, [activeId, connected, me.id, refreshRooms])

  async function openRoom(room: Room) {
    setActiveId(room.id); setTypingUsers({}); setShowInfo(false)
    setReadPositions(Object.fromEntries(room.members.map(m => [m.id, m.lastReadMessageId])))
    const page = await api.history(room.id)
    setMessages([...page.messages].reverse())
    setHasMore(page.hasMore)
    await api.markRead(room.id).catch(() => {})
    refreshRooms()
  }

  async function loadOlder() {
    if (activeId == null || messages.length === 0) return
    const page = await api.history(activeId, messages[0].id)
    setMessages(prev => mergeMessages(prev, page.messages))
    setHasMore(page.hasMore)
  }

  function publish(p: Pending) {
    const client = clientRef.current
    if (client?.connected) {
      client.publish({ destination: `/app/rooms/${p.roomId}/send`, body: JSON.stringify({ content: p.content, type: p.type, imageUrl: p.imageUrl, clientMessageId: p.clientMessageId, replyToId: p.replyToId ? String(p.replyToId) : undefined }) })
    } else {
      pendingRef.current.push(p); setPendingCount(pendingRef.current.length)
      flash('連線中斷，訊息會在重新連線後送出')
    }
  }

  function send() {
    const text = draft.trim()
    if (!text || activeId == null) return
    publish({ clientMessageId: newClientId(), roomId: activeId, content: text, type: 'TEXT', replyToId: replyTo?.id })
    setDraft(''); setReplyTo(null)
    publishTyping(false)
  }

  async function sendImageFile(file: File) {
    if (activeId == null) return
    if (file.size > 10 * 1024 * 1024) { flash('圖片不可超過 10MB'); return }
    try {
      const msg = await api.uploadImage(activeId, file, draft.trim(), newClientId(), replyTo?.id)
      setMessages(prev => mergeMessages(prev, [msg]))
      setDraft(''); setReplyTo(null); refreshRooms()
    } catch (err) { flash(err instanceof Error ? err.message : '圖片上傳失敗') }
  }

  function publishTyping(typing: boolean) {
    if (activeId == null || !clientRef.current?.connected) return
    const now = Date.now()
    if (typing && now - lastTypingSent.current < 2000) return
    lastTypingSent.current = now
    clientRef.current.publish({
      destination: `/app/rooms/${activeId}/typing`,
      body: JSON.stringify({ typing }),
    })
  }

  function onDraftChange(v: string) {
    setDraft(v)
    publishTyping(true)
    if (typingTimer.current) clearTimeout(typingTimer.current)
    typingTimer.current = setTimeout(() => publishTyping(false), 2500)
  }

  async function startDirect(user: User) {
    try {
      const room = await api.direct(user.id)
      refreshRooms(); openRoom(room)
    } catch (err) { flash(err instanceof Error ? err.message : '無法開啟聊天') }
  }

  async function createGroup() {
    const name = prompt('群組名稱')
    if (!name?.trim()) return
    const room = await api.group(name.trim(), friends.friends.map(f => f.user.id))
    refreshRooms(); openRoom(room)
  }

  async function editMsg(m: Message) {
    if (activeId == null) return
    const next = prompt('編輯訊息', m.content)
    if (next == null || !next.trim() || next.trim() === m.content) return
    try {
      const updated = await api.editMessage(activeId, m.id, next.trim())
      setMessages(prev => mergeMessages(prev, [updated]))
    } catch (err) { flash(err instanceof Error ? err.message : '編輯失敗') }
  }

  async function deleteMsg(m: Message) {
    if (activeId == null || !confirm('刪除這則訊息？')) return
    try {
      const updated = await api.deleteMessage(activeId, m.id)
      setMessages(prev => mergeMessages(prev, [updated])); refreshRooms()
    } catch (err) { flash(err instanceof Error ? err.message : '刪除失敗') }
  }

  async function reactMsg(m: Message, emoji: string) {
    if (activeId == null) return
    setReactingId(null)
    try {
      const updated = await api.react(activeId, m.id, emoji)
      // Direct replace: REST payload carries my reactedByMe (broadcasts don't).
      setMessages(prev => prev.map(x => x.id === updated.id ? updated : x))
    } catch (err) { flash(err instanceof Error ? err.message : '反應失敗') }
  }

  const active = rooms.find(r => r.id === activeId)
  const typingNames = Object.values(typingUsers)
  const friendIds = new Set(friends.friends.map(f => f.user.id))
  const outgoingIds = new Set(friends.outgoing.map(f => f.user.id))
  const lastMine = [...messages].reverse().find(m => m.senderId === me.id && !m.deleted)
  const membersWithRead = active?.members.map(m => ({
    ...m, lastReadMessageId: Math.max(m.lastReadMessageId, readPositions[m.id] ?? 0),
  })) ?? []
  const onlineUsers = users.filter(u => u.online)

  return (
    <div className={activeId != null ? 'layout in-chat' : 'layout'}>
      <aside className="sidebar">
        <header>
          <div className="me-head">
            <Avatar name={me.displayName} online={connected} />
            <strong>{me.displayName}</strong>
          </div>
          <button className="ghost" onClick={onLogout}>登出</button>
        </header>
        {!connected && <p className="conn-banner">連線中斷，重新連線中…{pendingCount > 0 && `（${pendingCount} 則待送）`}</p>}
        {notice && <p className="conn-banner">{notice}</p>}
        <input className="search" placeholder="搜尋使用者" value={search}
               onChange={e => setSearch(e.target.value)} />

        {onlineUsers.length > 0 && !search && (
          <div className="online-row">
            {onlineUsers.map(u => (
              <button key={u.id} className="online-user" onClick={() => startDirect(u)}>
                <Avatar name={u.displayName} online />
                <span>{u.displayName}</span>
              </button>
            ))}
          </div>
        )}

        {friends.incoming.length > 0 && (
          <>
            <div className="section-head"><h2>好友邀請</h2></div>
            <ul className="user-list">
              {friends.incoming.map((f: Friend) => (
                <li key={f.friendshipId} className="user-row">
                  <Avatar name={f.user.displayName} online={f.user.online} />
                  <span className="grow">{f.user.displayName}</span>
                  <button className="small primary" onClick={async () => { await api.acceptFriend(f.friendshipId); refreshSocial() }}>接受</button>
                  <button className="small ghost" onClick={async () => { await api.removeFriend(f.friendshipId); refreshSocial() }}>拒絕</button>
                </li>
              ))}
            </ul>
          </>
        )}

        <div className="section-head">
          <h2>聊天</h2>
          <button className="ghost" onClick={createGroup}>＋ 群組</button>
        </div>
        <div className="tabs">
          <button className={inboxTab === 'main' ? 'tab active' : 'tab'} onClick={() => setInboxTab('main')}>聊天</button>
          <button className={inboxTab === 'requests' ? 'tab active' : 'tab'} onClick={() => setInboxTab('requests')}>
            陌生訊息{rooms.filter(r => r.inboxStatus === 'REQUEST').length > 0 &&
              ` (${rooms.filter(r => r.inboxStatus === 'REQUEST').length})`}
          </button>
        </div>
        <ul className="room-list">
          {rooms.filter(r => inboxTab === 'requests' ? r.inboxStatus === 'REQUEST' : r.inboxStatus !== 'REQUEST').map(room => {
            const other = room.members.find(m => m.id !== me.id)
            return (
              <li key={room.id}>
                <button className={room.id === activeId ? 'room active' : 'room'} onClick={() => openRoom(room)}>
                  <Avatar name={room.name} online={room.type === 'DIRECT' && !!other?.online} />
                  <span className="room-main">
                    <span className="room-name">{room.name}</span>
                    <span className={room.unreadCount > 0 && room.id !== activeId ? 'room-preview unread' : 'room-preview'}>
                      {previewText(room.lastMessage)}
                    </span>
                  </span>
                  <span className="room-meta">
                    {room.lastMessage && <time>{formatTime(room.lastMessage.createdAt)}</time>}
                    {room.unreadCount > 0 && room.id !== activeId && <span className="badge">{room.unreadCount}</span>}
                  </span>
                </button>
              </li>
            )
          })}
          {rooms.filter(r => inboxTab === 'requests' ? r.inboxStatus === 'REQUEST' : r.inboxStatus !== 'REQUEST').length === 0 &&
            <li className="empty">{inboxTab === 'requests' ? '沒有陌生訊息' : '還沒有聊天，從下方找人開始'}</li>}
        </ul>

        <div className="section-head"><h2>{search ? '搜尋結果' : '使用者'}</h2></div>
        <ul className="user-list">
          {users.map(u => (
            <li key={u.id} className="user-row">
              <button className="user grow" onClick={() => startDirect(u)}>
                <Avatar name={u.displayName} online={u.online} />
                <span>{u.displayName}</span>
                <span className="muted">{u.online ? '線上' : '離線'}</span>
              </button>
              {friendIds.has(u.id)
                ? <span className="muted">好友</span>
                : outgoingIds.has(u.id)
                  ? <span className="muted">已邀請</span>
                  : <button className="small ghost" onClick={async () => {
                      try { await api.friendRequest(u.id); refreshSocial(); flash('好友邀請已送出') }
                      catch (err) { flash(err instanceof Error ? err.message : '送出失敗') }
                    }}>加好友</button>}
            </li>
          ))}
          {users.length === 0 && <li className="empty">找不到使用者</li>}
        </ul>

        {blocked.length > 0 && (
          <>
            <div className="section-head"><h2>已封鎖</h2></div>
            <ul className="user-list">
              {blocked.map(u => (
                <li key={u.id} className="user-row">
                  <span className="grow">{u.displayName}</span>
                  <button className="small ghost" onClick={async () => { await api.unblock(u.id); refreshSocial(); refreshUsers(search) }}>解除封鎖</button>
                </li>
              ))}
            </ul>
          </>
        )}
      </aside>

      <main className="chat">
        {active ? (
          <>
            <header className="chat-head">
              <button className="ghost back" onClick={() => setActiveId(null)}>‹</button>
              <Avatar name={active.name}
                      online={active.type === 'DIRECT' && active.members.some(m => m.id !== me.id && m.online)} />
              <div className="grow">
                <strong>{active.name}</strong>
                <div className="muted">
                  {active.type === 'DIRECT'
                    ? (active.members.find(m => m.id !== me.id)?.online ? '線上' : '離線')
                    : `${active.members.length} 位成員`}
                </div>
              </div>
              <button className="ghost" onClick={() => setShowInfo(v => !v)}>資訊</button>
            </header>

            {showInfo && (
              <div className="info-panel">
                {active.type === 'GROUP' && (
                  <>
                    <div className="info-actions">
                      {active.members.find(m => m.id === me.id)?.role === 'OWNER' && (
                        <button className="ghost" onClick={async () => {
                          const name = prompt('群組名稱', active.name)
                          if (name?.trim()) { await api.renameRoom(active.id, name.trim()); refreshRooms() }
                        }}>改名</button>
                      )}
                      <button className="ghost" onClick={async () => {
                        const candidates = users.filter(u => !active.members.some(m => m.id === u.id))
                        if (candidates.length === 0) { flash('沒有可加入的使用者'); return }
                        const pick = prompt(`輸入要加入的帳號：\n${candidates.map(u => u.username).join('、')}`)
                        const target = candidates.find(u => u.username === pick?.trim())
                        if (target) { await api.addMember(active.id, target.id); refreshRooms() }
                      }}>加成員</button>
                      <button className="ghost danger" onClick={async () => {
                        if (!confirm('離開這個群組？')) return
                        await api.leaveRoom(active.id); setActiveId(null); refreshRooms()
                      }}>離開群組</button>
                    </div>
                    <ul className="user-list">
                      {active.members.map(m => (
                        <li key={m.id} className="user-row">
                          <Avatar name={m.displayName} online={m.online} />
                          <span className="grow">{m.displayName}{m.role === 'OWNER' && '（建立者）'}</span>
                          {active.members.find(x => x.id === me.id)?.role === 'OWNER' && m.id !== me.id && (
                            <button className="small ghost danger" onClick={async () => {
                              if (confirm(`把 ${m.displayName} 移出群組？`)) {
                                await api.removeMember(active.id, m.id); refreshRooms()
                              }
                            }}>移除</button>
                          )}
                        </li>
                      ))}
                    </ul>
                  </>
                )}
                {active.type === 'DIRECT' && (() => {
                  const other = active.members.find(m => m.id !== me.id)
                  if (!other) return null
                  return (
                    <div className="info-actions">
                      <button className="ghost danger" onClick={async () => {
                        if (!confirm(`封鎖 ${other.displayName}？對方將無法再傳訊息給你。`)) return
                        await api.block(other.id); refreshSocial(); refreshUsers(search); flash('已封鎖')
                      }}>封鎖</button>
                    </div>
                  )
                })()}
              </div>
            )}

            <div className="messages">
              {hasMore && <button className="ghost load-older" onClick={loadOlder}>載入更早訊息</button>}
              {messages.map(m => (
                <div key={m.id} className={m.senderId === me.id ? 'msg mine' : 'msg'}>
                  {m.senderId !== me.id && active.type === 'GROUP' && <span className="sender">{m.senderDisplayName}</span>}
                  {!m.deleted && m.replyToId != null && (
                    <div className="quote">{m.replyToSender}：{m.replyToPreview}</div>
                  )}
                  {m.deleted ? (
                    <div className="bubble deleted">訊息已刪除</div>
                  ) : m.type === 'IMAGE' ? (
                    <div className="bubble image-bubble">
                      {m.imageUrl && <img src={m.imageUrl} alt={m.content || '相片'} loading="lazy" />}
                      {m.content && <div>{m.content}</div>}
                    </div>
                  ) : (
                    <div className="bubble">{m.content}</div>
                  )}
                  {!m.deleted && (m.reactions?.length ?? 0) > 0 && (
                    <span className="reactions">
                      {m.reactions.map(r => (
                        <button key={r.emoji} className={r.reactedByMe ? 'reaction mine' : 'reaction'}
                                onClick={() => reactMsg(m, r.emoji)}>{r.emoji} {r.count}</button>
                      ))}
                    </span>
                  )}
                  {reactingId === m.id && (
                    <span className="reaction-picker">
                      {REACTION_EMOJIS.map(e => (
                        <button key={e} onClick={() => reactMsg(m, e)}>{e}</button>
                      ))}
                    </span>
                  )}
                  <span className="msg-meta">
                    <time>{formatTime(m.createdAt)}</time>
                    {m.editedAt && !m.deleted && <span>已編輯</span>}
                    {lastMine?.id === m.id && isReadByOthers(m, membersWithRead, me.id) && <span>已讀</span>}
                    {!m.deleted && (
                      <>
                        <button className="mini" onClick={() => setReactingId(reactingId === m.id ? null : m.id)}>反應</button>
                        <button className="mini" onClick={() => setReplyTo(m)}>回覆</button>
                      </>
                    )}
                    {m.senderId === me.id && !m.deleted && (
                      <>
                        {m.type === 'TEXT' && <button className="mini" onClick={() => editMsg(m)}>編輯</button>}
                        <button className="mini" onClick={() => deleteMsg(m)}>刪除</button>
                      </>
                    )}
                  </span>
                </div>
              ))}
              <div ref={bottomRef} />
            </div>
            {active.inboxStatus === 'REQUEST' && (
              <div className="reply-bar">
                <span className="grow">陌生訊息請求：接受後移入聊天列表，拒絕後對方不能再傳。</span>
                <button className="small primary" onClick={async () => { await api.acceptRequest(active.id); refreshRooms() }}>接受</button>
                <button className="small ghost" onClick={async () => { await api.declineRequest(active.id); setActiveId(null); refreshRooms() }}>拒絕</button>
              </div>
            )}
            <div className="typing">
              {typingNames.length > 0 && `${typingNames.join('、')} 正在輸入…`}
              {!connected && '連線中斷，重新連線中…'}
            </div>
            {replyTo && (
              <div className="reply-bar">
                <span className="grow">回覆 {replyTo.senderDisplayName}：{replyTo.type === 'IMAGE' ? '相片' : replyTo.content.slice(0, 60)}</span>
                <button className="ghost" onClick={() => setReplyTo(null)}>取消</button>
              </div>
            )}
            <form className="composer" onSubmit={e => { e.preventDefault(); send() }}>
              <label className="ghost file-label" title="傳送相片">相片
                <input type="file" accept="image/jpeg,image/png,image/webp" hidden
                       onChange={e => { const f = e.target.files?.[0]; if (f) sendImageFile(f); e.target.value = '' }} />
              </label>
              <input value={draft} onChange={e => onDraftChange(e.target.value)}
                     placeholder="輸入訊息" maxLength={2000} />
              <button className="primary" disabled={!draft.trim()}>送出</button>
            </form>
          </>
        ) : (
          <div className="center muted">選擇聊天，或點左側使用者開始對話</div>
        )}
      </main>
    </div>
  )
}
