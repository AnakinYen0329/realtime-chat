package com.yensf.chat.repository;
import com.yensf.chat.domain.Message;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
public interface MessageRepository extends JpaRepository<Message, Long> {
    List<Message> findByRoomIdAndIdLessThanOrderByIdDesc(Long roomId, Long beforeId, Pageable pageable);
    Optional<Message> findTopByRoomIdOrderByIdDesc(Long roomId);
    long countByRoomIdAndIdGreaterThanAndSenderIdNotAndDeletedAtIsNull(Long roomId, long afterId, Long senderId);
    Optional<Message> findBySenderIdAndClientMessageId(Long senderId, String clientMessageId);
    @Query("select coalesce(max(m.id),0) from Message m where m.room.id = :roomId")
    long maxIdInRoom(@Param("roomId") Long roomId);
}
