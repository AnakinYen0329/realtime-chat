package com.yensf.chat.repository;
import com.yensf.chat.domain.MessageReaction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
public interface ReactionRepository extends JpaRepository<MessageReaction, Long> {
    List<MessageReaction> findByMessageIdIn(Collection<Long> messageIds);
    Optional<MessageReaction> findByMessageIdAndUserId(Long messageId, Long userId);
    void deleteByMessageId(Long messageId);
}
