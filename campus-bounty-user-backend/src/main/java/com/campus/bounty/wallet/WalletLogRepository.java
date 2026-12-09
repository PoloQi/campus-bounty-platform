package com.campus.bounty.wallet;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

public interface WalletLogRepository extends JpaRepository<WalletLog, Long> {
    List<WalletLog> findByUserIdOrderByIdDesc(Long userId);

    List<WalletLog> findByOrderIdOrderByIdAsc(Long orderId);

    List<WalletLog> findByUserIdAndAccountOrderByIdDesc(Long userId, WalletAccount account);

    /**
     * 助手用：只取某个账户的最近若干条。
     *
     * <p>只取 AVAILABLE 腿是刻意的：冻结/解冻会写两条腿，两条都展示会让用户以为
     * 同一笔钱动了两次。分页而不是全量，则是因为有人流水上千条。
     */
    List<WalletLog> findByUserIdAndAccountOrderByIdDesc(Long userId, WalletAccount account, Pageable pageable);

    long countByOrderIdAndTypeIn(Long orderId, java.util.Collection<String> types);

    /**
     * 按账户汇总每个用户的流水净额，供对账逐用户比对。
     * 一次查询拿全量，避免对 N 个用户各查一次。
     */
    @Query("""
            select l.userId as userId, coalesce(sum(l.amount), 0) as total
            from WalletLog l
            where l.account = :account
            group by l.userId
            """)
    List<AccountTotal> totalGroupedByAccount(@Param("account") WalletAccount account);

    @Query("""
            select coalesce(sum(l.amount), 0) from WalletLog l
            where l.userId = :userId and l.account = :account
            """)
    BigDecimal totalByAccount(@Param("userId") Long userId, @Param("account") WalletAccount account);

    @Query("select coalesce(sum(l.amount), 0) from WalletLog l where l.account = :account")
    BigDecimal totalAllByAccount(@Param("account") WalletAccount account);

    interface AccountTotal {
        Long getUserId();

        BigDecimal getTotal();
    }
}
