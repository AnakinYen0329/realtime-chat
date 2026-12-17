package com.yensf.chat.repository;
import com.yensf.chat.domain.Friendship;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
public interface FriendshipRepository extends JpaRepository<Friendship, Long> {
    Optional<Friendship> findByPairKey(String pairKey);
    List<Friendship> findByRequesterIdOrAddresseeId(Long requesterId, Long addresseeId);
}
