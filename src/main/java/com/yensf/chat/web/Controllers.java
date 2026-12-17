package com.yensf.chat.web;

import com.yensf.chat.domain.AppUser;
import com.yensf.chat.service.*;
import com.yensf.chat.web.Dtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

public final class Controllers {
    private Controllers() {}

    @RestController
    @RequestMapping("/api/auth")
    @Tag(name = "Auth", description = "註冊 / 登入（JWT）")
    public static class AuthController {
        private final AuthService auth;
        public AuthController(AuthService auth) { this.auth = auth; }

        @PostMapping("/register")
        @ResponseStatus(HttpStatus.CREATED)
        @Operation(summary = "註冊")
        public AuthResponse register(@Valid @RequestBody RegisterRequest req, HttpServletRequest http) {
            return auth.register(req, http.getRemoteAddr());
        }

        @PostMapping("/login")
        @Operation(summary = "登入（帳號或 Email）")
        public AuthResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
            return auth.login(req, http.getRemoteAddr());
        }
    }

    @RestController
    @RequestMapping("/api")
    @Tag(name = "Chat", description = "聊天室 / 訊息 / 已讀未讀 / 好友 / 封鎖")
    public static class ChatController {
        private final AuthService auth;
        private final ChatService chat;
        private final SocialService social;
        private final PresenceService presence;
        public ChatController(AuthService auth, ChatService chat, SocialService social,
                              PresenceService presence) {
            this.auth = auth; this.chat = chat; this.social = social; this.presence = presence;
        }

        @GetMapping("/me")
        @Operation(summary = "目前登入使用者")
        public UserDto me(@AuthenticationPrincipal Long userId) {
            AppUser me = auth.requireUser(userId);
            return UserDto.of(me, presence.isOnline(me.getId()));
        }

        @GetMapping("/users")
        @Operation(summary = "搜尋使用者（帳號或顯示名稱，附線上狀態，最多 50 筆）")
        public List<UserDto> users(@AuthenticationPrincipal Long userId,
                                   @RequestParam(required = false) String q) {
            return chat.searchUsers(auth.requireUser(userId), q);
        }

        // ---- friends & blocks ----
        @GetMapping("/friends")
        @Operation(summary = "好友、收到的邀請、送出的邀請")
        public FriendsResponse friends(@AuthenticationPrincipal Long userId) {
            return social.list(auth.requireUser(userId));
        }

        @PostMapping("/friends/requests")
        @ResponseStatus(HttpStatus.CREATED)
        @Operation(summary = "送出好友邀請（對方已邀請我時視為接受）")
        public FriendDto friendRequest(@AuthenticationPrincipal Long userId,
                                       @Valid @RequestBody FriendRequestBody req) {
            return social.request(auth.requireUser(userId), req.userId());
        }

        @PostMapping("/friends/requests/{id}/accept")
        @Operation(summary = "接受好友邀請")
        public FriendDto acceptFriend(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
            return social.accept(auth.requireUser(userId), id);
        }

        @DeleteMapping("/friends/{id}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Operation(summary = "拒絕/取消邀請或解除好友")
        public void removeFriend(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
            social.remove(auth.requireUser(userId), id);
        }

        @GetMapping("/blocks")
        @Operation(summary = "我封鎖的使用者")
        public List<UserDto> blocks(@AuthenticationPrincipal Long userId) {
            return social.blockedUsers(auth.requireUser(userId));
        }

        @PostMapping("/blocks/{targetId}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Operation(summary = "封鎖使用者（同時移除好友關係）")
        public void block(@AuthenticationPrincipal Long userId, @PathVariable Long targetId) {
            social.block(auth.requireUser(userId), targetId);
        }

        @DeleteMapping("/blocks/{targetId}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Operation(summary = "解除封鎖")
        public void unblock(@AuthenticationPrincipal Long userId, @PathVariable Long targetId) {
            social.unblock(auth.requireUser(userId), targetId);
        }

        // ---- rooms ----
        @GetMapping("/rooms")
        @Operation(summary = "我的聊天室（含最後訊息與未讀數）")
        public List<RoomDto> rooms(@AuthenticationPrincipal Long userId) {
            return chat.myRooms(auth.requireUser(userId));
        }

        @PostMapping("/rooms/group")
        @ResponseStatus(HttpStatus.CREATED)
        @Operation(summary = "建立群組聊天室")
        public RoomDto group(@AuthenticationPrincipal Long userId,
                             @Valid @RequestBody CreateGroupRequest req) {
            return chat.createGroup(auth.requireUser(userId), req.name(), req.memberIds());
        }

        @PostMapping("/rooms/direct")
        @Operation(summary = "開啟一對一聊天室（同一對人重用同一間）")
        public RoomDto direct(@AuthenticationPrincipal Long userId,
                              @Valid @RequestBody DirectRequest req) {
            return chat.openDirect(auth.requireUser(userId), req.userId());
        }

        @PostMapping("/rooms/{roomId}/accept-request")
        @Operation(summary = "接受陌生訊息請求（移入主要聊天列表）")
        public RoomDto acceptRequest(@AuthenticationPrincipal Long userId, @PathVariable Long roomId) {
            return chat.acceptRequest(auth.requireUser(userId), roomId);
        }

        @PostMapping("/rooms/{roomId}/decline-request")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Operation(summary = "拒絕陌生訊息請求（對方不能再傳）")
        public void declineRequest(@AuthenticationPrincipal Long userId, @PathVariable Long roomId) {
            chat.declineRequest(auth.requireUser(userId), roomId);
        }

        @PostMapping("/rooms/{roomId}/members")
        @Operation(summary = "加成員進群組")
        public RoomDto addMember(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                 @Valid @RequestBody AddMemberRequest req) {
            return chat.addMember(auth.requireUser(userId), roomId, req.userId());
        }

        @PatchMapping("/rooms/{roomId}")
        @Operation(summary = "群組改名（僅建立者）")
        public RoomDto rename(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                              @Valid @RequestBody RenameRoomRequest req) {
            return chat.renameRoom(auth.requireUser(userId), roomId, req.name());
        }

        @DeleteMapping("/rooms/{roomId}/members/{memberId}")
        @Operation(summary = "把成員移出群組（僅建立者）")
        public RoomDto removeMember(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                    @PathVariable Long memberId) {
            return chat.removeMember(auth.requireUser(userId), roomId, memberId);
        }

        @PostMapping("/rooms/{roomId}/leave")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        @Operation(summary = "離開群組（建立者離開時所有權移交資深成員）")
        public void leave(@AuthenticationPrincipal Long userId, @PathVariable Long roomId) {
            chat.leaveRoom(auth.requireUser(userId), roomId);
        }

        // ---- messages ----
        @GetMapping("/rooms/{roomId}/messages")
        @Operation(summary = "歷史訊息（cursor 分頁：beforeId 往前翻）")
        public MessagePage history(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                   @RequestParam(required = false) Long beforeId,
                                   @RequestParam(defaultValue = "30") int size) {
            return chat.history(auth.requireUser(userId), roomId, beforeId, size);
        }

        @PostMapping("/rooms/{roomId}/messages")
        @ResponseStatus(HttpStatus.CREATED)
        @Operation(summary = "送訊息（REST 版；type=IMAGE 時帶 imageUrl，clientMessageId 可防重送）")
        public MessageDto send(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                               @Valid @RequestBody SendMessageRequest req) {
            return chat.send(auth.requireUser(userId), roomId, req);
        }

        @PostMapping(value = "/rooms/{roomId}/messages/image",
                consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
        @ResponseStatus(HttpStatus.CREATED)
        @Operation(summary = "上傳圖片訊息（檔案驗證後存物件儲存 R2/MinIO，未設定時存本機）")
        public MessageDto sendImage(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                    @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                    @RequestParam(required = false) String caption,
                                    @RequestParam(required = false) String clientMessageId,
                                    @RequestParam(required = false) Long replyToId) {
            return chat.sendImageUpload(auth.requireUser(userId), roomId, file, caption,
                    clientMessageId, replyToId);
        }

        @PatchMapping("/rooms/{roomId}/messages/{messageId}")
        @Operation(summary = "編輯自己的訊息")
        public MessageDto edit(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                               @PathVariable Long messageId,
                               @Valid @RequestBody EditMessageRequest req) {
            return chat.editMessage(auth.requireUser(userId), roomId, messageId, req.content());
        }

        @DeleteMapping("/rooms/{roomId}/messages/{messageId}")
        @Operation(summary = "刪除自己的訊息（軟刪除，歷史顯示已刪除）")
        public MessageDto delete(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                 @PathVariable Long messageId) {
            return chat.deleteMessage(auth.requireUser(userId), roomId, messageId);
        }

        @PostMapping("/rooms/{roomId}/messages/{messageId}/reactions")
        @Operation(summary = "切換訊息反應（同一個再按一次取消，換一個取代）")
        public MessageDto react(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                                @PathVariable Long messageId,
                                @Valid @RequestBody ReactionRequest req) {
            return chat.toggleReaction(auth.requireUser(userId), roomId, messageId, req.emoji());
        }

        @PostMapping("/rooms/{roomId}/read")
        @Operation(summary = "標記已讀（不帶 messageId = 讀到最新）")
        public ReadEvent read(@AuthenticationPrincipal Long userId, @PathVariable Long roomId,
                              @RequestBody(required = false) Map<String, Long> body) {
            Long upTo = body == null ? null : body.get("messageId");
            return chat.markRead(auth.requireUser(userId), roomId, upTo);
        }
    }
}
