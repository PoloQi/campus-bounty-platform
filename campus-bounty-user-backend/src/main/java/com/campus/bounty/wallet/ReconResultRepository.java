package com.campus.bounty.wallet;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface ReconResultRepository extends JpaRepository<ReconResult, Long> {
    Optional<ReconResult> findByBizDate(LocalDate bizDate);

    Optional<ReconResult> findTopByOrderByBizDateDesc();
}
