package com.yensf.chat.repository;
import com.yensf.chat.domain.RoomMember;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
public interface MemberRepository extends JpaRepository<RoomMember, Long> {
    Optional<RoomMember> findByRoomIdAndUserId(Long roomId, Long userId);
    boolean existsByRoomIdAndUserId(Long roomId, Long userId);
    List<RoomMember> findByRoomId(Long roomId);
    List<RoomMember> findByRoomIdOrderByJoinedAtAscIdAsc(Long roomId);
    List<RoomMember> findByUserId(Long userId);
}
