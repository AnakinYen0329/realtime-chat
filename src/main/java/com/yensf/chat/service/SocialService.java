package com.yensf.chat.service;

import com.yensf.chat.domain.*;
import com.yensf.chat.repository.*;
import com.yensf.chat.web.ApiException;
import com.yensf.chat.web.Dtos.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/** Friend requests and blocks. Blocking either way stops direct contact. */
@Service
public class SocialService {
    private final UserRepository users;
    private final FriendshipRepository friendships;
    private final BlockRepository blocks;
    private final PresenceService presence;
    private final RoomRepository rooms;
    private final MemberRepository members;

    public SocialService(UserRepository users, FriendshipRepository friendships,
                         BlockRepository blocks, PresenceService presence,
                         RoomRepository rooms, MemberRepository members) {
        this.users = users; this.friendships = friendships;
        this.blocks = blocks; this.presence = presence;
        this.rooms = rooms; this.members = members;
    }

    /** Becoming friends moves any message-request direct room to the main inbox. */
    private void acceptDirectInbox(Long a, Long b) {
        rooms.findByDirectKey(pairKey(a, b)).ifPresent(room ->
            members.findByRoomId(room.getId()).forEach(m -> {
                if (m.getInboxStatus() == RoomMember.InboxStatus.REQUEST)
                    m.setInboxStatus(RoomMember.InboxStatus.ACCEPTED);
            }));
    }

    static String pairKey(Long a, Long b) {
        return Math.min(a, b) + ":" + Math.max(a, b);
    }

    @Transactional(readOnly = true)
    public FriendsResponse list(AppUser me) {
        List<FriendDto> friends = new ArrayList<>(), incoming = new ArrayList<>(), outgoing = new ArrayList<>();
        for (Friendship f : friendships.findByRequesterIdOrAddresseeId(me.getId(), me.getId())) {
            boolean iRequested = f.getRequester().getId().equals(me.getId());
            AppUser other = iRequested ? f.getAddressee() : f.getRequester();
            FriendDto dto = new FriendDto(f.getId(),
                    UserDto.of(other, presence.isOnline(other.getId())),
                    f.getStatus().name(), iRequested ? "OUTGOING" : "INCOMING");
            if (f.getStatus() == Friendship.Status.ACCEPTED) friends.add(dto);
            else if (iRequested) outgoing.add(dto);
            else incoming.add(dto);
        }
        return new FriendsResponse(friends, incoming, outgoing);
    }

    @Transactional
    public FriendDto request(AppUser me, Long targetId) {
        if (targetId.equals(me.getId())) throw ApiException.badRequest("不能加自己為好友");
        AppUser target = users.findById(targetId)
                .orElseThrow(() -> ApiException.notFound("使用者不存在"));
        if (blocks.blockedEitherWay(me.getId(), targetId))
            throw ApiException.forbidden("無法傳送好友邀請");
        var existing = friendships.findByPairKey(pairKey(me.getId(), targetId));
        if (existing.isPresent()) {
            Friendship f = existing.get();
            if (f.getStatus() == Friendship.Status.ACCEPTED)
                throw ApiException.conflict("已經是好友");
            if (f.getRequester().getId().equals(me.getId()))
                throw ApiException.conflict("邀請已送出");
            // They already invited me: sending back counts as accepting.
            f.accept();
            acceptDirectInbox(me.getId(), targetId);
            return dto(f, me);
        }
        return dto(friendships.save(new Friendship(me, target)), me);
    }

    @Transactional
    public FriendDto accept(AppUser me, Long friendshipId) {
        Friendship f = requireAddressee(me, friendshipId);
        f.accept();
        acceptDirectInbox(f.getRequester().getId(), f.getAddressee().getId());
        return dto(f, me);
    }

    /** Reject an incoming request, cancel an outgoing one, or unfriend. */
    @Transactional
    public void remove(AppUser me, Long friendshipId) {
        Friendship f = friendships.findById(friendshipId)
                .orElseThrow(() -> ApiException.notFound("好友關係不存在"));
        if (!f.getRequester().getId().equals(me.getId())
                && !f.getAddressee().getId().equals(me.getId()))
            throw ApiException.forbidden("這不是你的好友關係");
        friendships.delete(f);
    }

    @Transactional
    public void block(AppUser me, Long targetId) {
        if (targetId.equals(me.getId())) throw ApiException.badRequest("不能封鎖自己");
        AppUser target = users.findById(targetId)
                .orElseThrow(() -> ApiException.notFound("使用者不存在"));
        if (!blocks.existsByBlockerIdAndBlockedId(me.getId(), targetId))
            blocks.save(new UserBlock(me, target));
        // Blocking also drops any friendship/request between the pair.
        friendships.findByPairKey(pairKey(me.getId(), targetId)).ifPresent(friendships::delete);
    }

    @Transactional
    public void unblock(AppUser me, Long targetId) {
        blocks.findByBlockerIdAndBlockedId(me.getId(), targetId).ifPresent(blocks::delete);
    }

    @Transactional(readOnly = true)
    public List<UserDto> blockedUsers(AppUser me) {
        return blocks.findByBlockerId(me.getId()).stream()
                .map(b -> UserDto.of(b.getBlocked(), false)).toList();
    }

    @Transactional(readOnly = true)
    public boolean blockedEitherWay(Long a, Long b) { return blocks.blockedEitherWay(a, b); }

    private Friendship requireAddressee(AppUser me, Long friendshipId) {
        Friendship f = friendships.findById(friendshipId)
                .orElseThrow(() -> ApiException.notFound("好友邀請不存在"));
        if (!f.getAddressee().getId().equals(me.getId()))
            throw ApiException.forbidden("只有被邀請的人可以接受");
        return f;
    }

    private FriendDto dto(Friendship f, AppUser me) {
        boolean iRequested = f.getRequester().getId().equals(me.getId());
        AppUser other = iRequested ? f.getAddressee() : f.getRequester();
        return new FriendDto(f.getId(), UserDto.of(other, presence.isOnline(other.getId())),
                f.getStatus().name(), iRequested ? "OUTGOING" : "INCOMING");
    }
}
