package com.vn.vitalcare.module.iomt.sharing.repo;

import com.vn.vitalcare.domain.iomt.sharing.EmergencyNotice;
import com.vn.vitalcare.domain.iomt.sharing.EscalationCall;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Emergency notices to caregivers (BF-06). */
public interface EmergencyNoticeRepository extends JpaRepository<EmergencyNotice, Long> {

    @EntityGraph(attributePaths = {"alert", "customer", "recipient", "permission"})
    @Query("select n from EmergencyNotice n where n.recipient.id = :userId order by n.notifiedAt desc")
    List<EmergencyNotice> findForRecipient(@Param("userId") Long userId, Pageable page);

    @EntityGraph(attributePaths = {"alert", "customer", "recipient", "permission"})
    @Query("select n from EmergencyNotice n where n.id = :id")
    Optional<EmergencyNotice> findWithDetails(@Param("id") Long id);

    /**
     * Due: still pending past the delay, on an alert nobody at the clinic has taken up either (acknowledged,
     * resolved or dismissed alerts are left alone). Locked and skipped if another sweep holds them.
     */
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.QueryHints(@jakarta.persistence.QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @EntityGraph(attributePaths = {"alert", "customer", "recipient"})
    @Query("select n from EmergencyNotice n where n.status = 'PENDING' and n.alert.status = 'OPEN' and n.notifiedAt <= :cutoff order by n.notifiedAt")
    List<EmergencyNotice> findDue(@Param("cutoff") OffsetDateTime cutoff, Pageable page);

    boolean existsByAlertIdAndRecipientId(Long alertId, Long recipientId);

    /**
     * Whether this caregiver was already told, since {@code since}, of a critical reading of this patient on an
     * alert the clinic has not closed: the same episode, so a second measure going critical does not ring again.
     */
    @Query("select count(n) > 0 from EmergencyNotice n where n.customer.id = :customerId and n.recipient.id = :recipientId"
            + " and n.notifiedAt >= :since and n.alert.status in ('OPEN', 'ACKNOWLEDGED')")
    boolean existsOpenEpisode(@Param("customerId") Long customerId, @Param("recipientId") Long recipientId,
                              @Param("since") OffsetDateTime since);
}
