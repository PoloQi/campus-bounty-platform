package com.campus.bounty.user;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(Long id);

    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    @Query("select u.role from User u where u.id = :id and u.status <> 'BANNED'")
    Optional<String> findActiveRole(@Param("id") Long id);

    /** 按昵称模糊搜索可私信的同学：只查学生、只查正常账号、排除自己。 */
    @Query("""
            select u from User u
            where u.role = 'STUDENT' and u.status = 'ACTIVE'
              and u.id <> :selfId
              and u.nickname is not null and u.nickname <> ''
              and lower(u.nickname) like :pattern escape '!'
            order by case when lower(u.nickname) like :prefix escape '!' then 0 else 1 end,
                     u.id desc
            """)
    List<User> searchActiveStudentsByNickname(@Param("pattern") String pattern,
                                              @Param("prefix") String prefix,
                                              @Param("selfId") Long selfId,
                                              Pageable pageable);
}
