# 即時聊天協作平台

Java 21 / Spring Boot 即時聊天：WebSocket + STOMP 即時訊息、Redis 線上狀態與跨實例廣播、PostgreSQL 訊息持久化。React / TypeScript 前端，Docker Compose 一鍵重現。

正式站：https://realtime-chat-yensf.onrender.com/（示範帳號 `demo / demo1234`；免費方案閒置會休眠，首次開啟約需 50 秒喚醒）

## 功能

- 註冊 / 登入（密碼 BCrypt；登入可用帳號或 Email）：短效 access JWT（15 分鐘）+ refresh token 都放 httpOnly cookie（SameSite=Lax），refresh rotation + 重用偵測（舊 token 被重用即撤銷整個 family）、DB 只存 SHA-256 hash、登出撤銷；Bearer header 保留給 API client 相容，前端不存 token
- 好友邀請 / 接受 / 解除、封鎖（封鎖後雙方不能再私聊）、搜尋使用者（帳號或顯示名稱）
- 陌生訊息匣：非好友私訊先進訊息請求匣，接受/回覆/加好友自動移入聊天列表，拒絕後對方不能再傳
- 一對一聊天室（同一對人自動重用同一間）與群組：加成員、改名、移除成員、離開（建立者離開自動移交）
- 即時訊息（STOMP）、打字中、線上狀態（多分頁 session 計數 + Redis TTL 心跳刷新）、已讀回執
- 訊息編輯 / 軟刪除、圖片訊息（檔案上傳：真實圖片驗證+重新編碼去 EXIF，存 R2/MinIO 物件儲存；亦可貼 https 網址）、引用回覆、訊息反應（每人一則、可切換/取代）、`clientMessageId` 冪等防重送
- 歷史訊息 cursor 分頁（`beforeId` 往前翻，不用 offset）
- 斷線自動重連（指數退避）+ 重連後補抓歷史與待送佇列
- 限流（登入/註冊/送訊息）、統一錯誤格式、Swagger API 文件、Actuator health

## 架構

![系統架構（WebSocket）](docs/architecture.png)

```mermaid
flowchart LR
  FE[React 前端] -->|REST /api| BE[Spring Boot 後端]
  FE <-->|WebSocket STOMP /ws| BE
  BE --> PG[(PostgreSQL<br/>使用者/聊天室/訊息)]
  BE --> R[(Redis<br/>線上狀態 + Pub/Sub 廣播)]
  BE -.->|多實例時經 Redis 轉發| BE2[其他後端實例]
```

設計重點：

- **訊息先存 DB 再推播**：對方離線也不遺失，上線後靠歷史與未讀數補齊。
- **WebSocket 握手驗 JWT**：httpOnly access cookie 隨 upgrade 送達、握手時擷取，STOMP CONNECT frame 驗證（非瀏覽器 client 也可帶 Bearer header）；前端重連前先 refresh，未登入直接拒絕。
- **Redis Pub/Sub 跨實例廣播**：事件發到 Redis，每個實例轉發給自己連著的用戶；來源實例略過自己的回音避免重複。Redis 掛掉時降級為單機直送，聊天不中斷。
- **線上狀態放 Redis（TTL）**：多實例共享同一份 presence；Redis 不可用時降級為本機記憶體。
- **未讀數用 lastReadMessageId 計算**，不逐則訊息寫已讀紀錄。
- **權限**：非聊天室成員讀寫訊息一律 403，STOMP `SUBSCRIBE` 房間主題也驗成員身分，不能偷聽別人的房間；一對一聊天室以 `directKey` 唯一鍵防重複建房。
- **冪等送訊息**：前端每則訊息帶 `clientMessageId`，斷線重送回同一則，不會重複。
- **限流**：登入/註冊依 IP、送訊息依使用者做滑動視窗限流（Redis sorted set + Lua 原子檢查，多實例共享；Redis 掛掉降級本機記憶體）。

## 快速開始（Docker）

前置：Docker（含 Compose）。

```bash
cp .env.example .env   # 改 JWT_SECRET（至少 32 bytes）
docker compose up --build
```

開啟 http://localhost:5174 ，示範帳號 `demo / demo1234`（另有 `alice / alice1234`、`bob / bob1234`）。開兩個瀏覽器視窗用不同帳號登入即可互傳訊息。

停止並清除資料：`docker compose down -v`

## 本機開發

```bash
# 後端（需 PostgreSQL + Redis，或用 compose 只起這兩個）
docker compose up -d postgres redis
JWT_SECRET=local-dev-secret-change-me-please-32bytes \
DATABASE_URL=jdbc:postgresql://localhost:5433/chat \
REDIS_PORT=6380 DEMO_SEED_ENABLED=true mvn spring-boot:run   # :8084

# 前端
cd frontend && npm install && npm run dev                    # :5174
```

API 文件：http://localhost:8084/swagger-ui.html

## API 摘要

| 方法 | 路徑 | 說明 |
|---|---|---|
| POST | `/api/auth/register`、`/api/auth/login` | 註冊 / 登入，設 httpOnly access+refresh cookie（body token 供 API 相容） |
| POST | `/api/auth/refresh`、`/api/auth/logout` | refresh rotation（重用撤銷 family）/ 登出撤銷並清 cookie |
| GET | `/api/me`、`/api/users?q=` | 自己 / 搜尋使用者（附線上狀態，最多 50 筆） |
| GET/POST/DELETE | `/api/friends`、`/api/friends/requests`、`/api/friends/{id}` | 好友邀請 / 接受 / 解除 |
| GET/POST/DELETE | `/api/blocks`、`/api/blocks/{userId}` | 封鎖名單 / 封鎖 / 解除 |
| GET | `/api/rooms` | 我的聊天室（最後訊息 + 未讀數） |
| POST | `/api/rooms/direct`、`/api/rooms/group` | 開一對一 / 建群組 |
| POST/DELETE | `/api/rooms/{id}/members`、`/api/rooms/{id}/members/{userId}` | 加成員 / 移除成員（建立者） |
| PATCH/POST | `/api/rooms/{id}`、`/api/rooms/{id}/leave` | 群組改名（建立者）/ 離開群組 |
| GET | `/api/rooms/{id}/messages?beforeId=&size=` | 歷史訊息（cursor 分頁） |
| POST | `/api/rooms/{id}/messages` | 送訊息（REST 版；`type=IMAGE` + `imageUrl` 為圖片訊息） |
| POST | `/api/rooms/{id}/messages/image` | 上傳圖片檔案（multipart，≤10MB，JPG/PNG/WebP 驗證後存 R2/MinIO） |
| PATCH/DELETE | `/api/rooms/{id}/messages/{messageId}` | 編輯 / 刪除自己的訊息 |
| POST | `/api/rooms/{id}/messages/{messageId}/reactions` | 切換訊息反應（送訊息帶 `replyToId` 為引用回覆） |
| POST | `/api/rooms/{id}/read` | 標記已讀 |

STOMP（連 `/ws`，access cookie 隨握手送達；或 CONNECT 帶 `Authorization: Bearer <JWT>`）：

- 送：`/app/rooms/{id}/send`、`/app/rooms/{id}/typing`、`/app/rooms/{id}/read`
- 訂閱：`/topic/rooms/{id}`（訊息，含編輯/刪除事件）、`/topic/rooms/{id}/typing`、`/topic/rooms/{id}/read`、`/topic/rooms/{id}/room`、`/topic/presence`（房間主題需成員身分）

## 測試

```bash
mvn test              # 後端 38 個：auth、聊天室、好友/封鎖、群組管理、編輯/刪除、圖片、引用回覆、反應、冪等、限流、權限、JWT、Redis 降級
cd frontend && npm test && npm run build
```

## 技術對照

| 技術 | 用途 |
|---|---|
| Java 21 / Spring Boot 3.5 | 後端主體 |
| Spring WebSocket + STOMP | 即時訊息、打字中、已讀事件 |
| Spring Security + JWT（jjwt）+ httpOnly cookie | REST 與 WebSocket CONNECT 驗證、refresh rotation |
| Spring Data JPA / PostgreSQL + Flyway | 使用者、聊天室、訊息持久化；schema migration（validate） |
| Redis（Spring Data Redis） | 線上狀態、Pub/Sub 跨實例廣播、限流計數 |
| React / TypeScript / Vite | 前端（@stomp/stompjs） |
| Docker Compose / GitHub Actions | 一鍵重現與 CI（測試 + 全棧 smoke） |

## 更新紀錄

- 正式部署上線（2026-12-18）：單一 Render 免費服務（nginx + 後端同源）+ Neon PostgreSQL + Upstash Redis + Cloudflare R2（bucket `chat-images`，public 讀取、$1 用量警示），四平台皆免費方案。正式站註冊、WebSocket 聊天、圖片上傳至 R2 皆已實測。
- 正式部署準備（單一服務映像）：根目錄 `Dockerfile` 改為多階段單一容器（React 建置 + Spring Boot + nginx，nginx 監聽 `$PORT` 反代 `/api`、`/ws`、`/uploads` 到後端 8084，同源讓 SameSite=Lax cookie 直接可用、免 CORS）；`docker-compose.yml` 同步改為單一 `app` 服務（5174 前端、8084 API），CI 全棧 smoke 驗證的就是部署映像。Redis 補 `REDIS_PASSWORD` / `REDIS_SSL` 環境變數（Upstash 需密碼+TLS，本機預設不變）。新增 `render.yaml`（Render 免費方案 Blueprint，密鑰在後台填、不進 repo）。

- Redis 限流：滑動視窗改 Redis sorted set + Lua（原子 prune/check/add，多實例共享同一上限），Redis 不可用降級本機記憶體；新增 Redis 路徑與降級測試。

- httpOnly cookie + refresh：access JWT 改短效（15 分鐘）httpOnly cookie，refresh token rotation（hash 存 DB、V3 migration）、重用偵測撤銷 family、登出撤銷；前端移除 localStorage token、401 自動 refresh 重試、WS 靠握手 cookie（重連前 refresh）；CORS credentials。

- Flyway migration：schema 改由 `db/migration` V1（全表）+ V2（補新欄位，冪等）管理，Hibernate `ddl-auto: validate` 只驗證不改表；既有資料庫以 baseline-on-migrate 標記 V1 後套用 V2+，新資料庫從 V1 建起。測試以隨機 H2 資料庫跑同一套 migration。

- 陌生訊息匣：非好友私訊進請求匣（接受/拒絕/回覆自動接受/加好友自動接受），前端聊天/陌生訊息雙分頁。
- 圖片檔案上傳：multipart 上傳、magic bytes+解碼驗證、像素上限、重新編碼去 EXIF/GPS、S3 相容物件儲存（R2/MinIO，compose 內建 MinIO 相容服務）、未設定時本機 `uploads/` 備援、前端相簿選檔。

## 誠實限制

- 已正式上線（Render 免費方案 + Neon + Upstash + R2），本機 Docker Compose 亦可完整重現。Render 免費方案閒置會休眠、首次開啟約需 50 秒喚醒。
- 沒有端到端加密、語音/視訊、推播通知。貼 https 圖片網址時伺服器不抓取（無 SSRF 面），但外連圖片有隱私/失效風險；檔案上傳則驗證後存物件儲存。
- 限流已移 Redis（多實例共享）；Redis 掛掉時降級為單實例記憶體版，該期間多實例合計上限會放寬。
- 認證已改 httpOnly cookie + refresh rotation；cookie `Secure` 預設關（本機 http），正式 HTTPS 部署須設 `COOKIE_SECURE=true`。CSRF 靠 SameSite=Lax，未加 CSRF token；access token 在到期前無法即時撤銷（15 分鐘窗），登出撤銷的是 refresh。
- 資料庫 schema 已上 Flyway（V1+V2）；既有 DB baseline 前提是欄位與 V1 相符，V2 只補已知新欄位，極舊/手改過的 schema 仍可能在 validate 時失敗、需人工對齊。
- Redis Pub/Sub 廣播已設計為多實例可用，但未做多實例壓測；效能數字不宣稱未測的。
- 線上狀態以連線/斷線事件為準，異常斷線可能短暫顯示線上（TTL 5 分鐘內修正）。

## 作者

顏聖峰 — https://github.com/AnakinYen0329
