package com.campus.bounty.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 证据与陈述。没有删除接口，也没有更新接口——补证只能追加。
 * 一条可以被修改的证据，在纠纷里就等于没有证据。
 */
@Entity
@Table(name = "t_case_evidence")
@Getter
@Setter
public class CaseEvidence {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private Long caseId;

    @Column(name = "uploader_id", nullable = false)
    private Long uploaderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private PartyRole party;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private EvidenceType type;

    @Column(length = 500)
    private String content;

    @Column(length = 300)
    private String url;

    /** 举证轮次：1 首发 / 2 补充。同一轮允许多条，轮次用来说明「这是新证据还是补强」 */
    @Column(name = "round_no", nullable = false, columnDefinition = "tinyint")
    private int roundNo = 1;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
