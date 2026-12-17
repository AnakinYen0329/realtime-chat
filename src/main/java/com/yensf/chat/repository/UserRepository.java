package com.yensf.chat.repository;
import com.yensf.chat.domain.AppUser;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
public interface UserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsernameIgnoreCase(String username);
    Optional<AppUser> findByEmailIgnoreCase(String email);
    boolean existsByUsernameIgnoreCase(String username);
    boolean existsByEmailIgnoreCase(String email);
    /** Search by username or display name; caller caps the page size. */
    @Query("select u from AppUser u where u.id <> :id and (lower(u.username) like lower(concat('%',:q,'%')) "
            + "or lower(u.displayName) like lower(concat('%',:q,'%'))) order by u.username asc")
    List<AppUser> search(@Param("q") String q, @Param("id") Long id, Pageable pageable);
    List<AppUser> findByIdNotOrderByUsernameAsc(Long id, Pageable pageable);
}
