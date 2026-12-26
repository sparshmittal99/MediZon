package com.medizon.repository;

import com.medizon.domain.Prescription;
import com.medizon.domain.PrescriptionStatus;
import com.medizon.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PrescriptionRepository extends JpaRepository<Prescription, Long> {
    List<Prescription> findByUserOrderByUploadedAtDesc(User user);

    @Query("select count(o) from CustomerOrder o where o.prescription = :p")
    long countOrdersWith(@Param("p") Prescription p);

    @Query("select count(u) from PrescriptionUse u where u.prescriptionItem.prescription = :p")
    long countOrderLinesWith(@Param("p") Prescription p);

    @Query("select count(o) from CustomerOrder o join o.awaitedPrescriptions a where a = :p")
    long countOrdersAwaiting(@Param("p") Prescription p);

    /** Some order was placed against it (as the order's prescription, a line's, or uploaded at checkout for it). */
    default boolean usedForOrders(Prescription p) {
        return countOrdersWith(p) > 0 || countOrderLinesWith(p) > 0 || countOrdersAwaiting(p) > 0;
    }
    List<Prescription> findByUserAndStatusOrderByReviewedAtDesc(User user, PrescriptionStatus status);
    Optional<Prescription> findByIdAndUser(Long id, User user);

    /**
     * With the pharmacist, oldest first: sent for review, or uploaded at checkout for an order that was placed. One
     * uploaded at checkout without an order placed is still only the customer's, and one they removed is gone unless a
     * placed order still waits for it.
     */
    @Query("""
            select p from Prescription p where p.status = com.medizon.domain.PrescriptionStatus.PENDING and ((p.removed = false and (p.checkoutUpload = false
              or exists (select 1 from CustomerOrder o join o.awaitedPrescriptions a where a = p)))
              or exists (select 1 from CustomerOrder o join o.awaitedPrescriptions a where a = p
                and o.status <> com.medizon.domain.OrderStatus.CANCELLED)) order by p.uploadedAt""")
    List<Prescription> findWithPharmacist();

    @Query("""
            select count(p) from Prescription p where p.status = com.medizon.domain.PrescriptionStatus.PENDING and ((p.removed = false and (p.checkoutUpload = false
              or exists (select 1 from CustomerOrder o join o.awaitedPrescriptions a where a = p)))
              or exists (select 1 from CustomerOrder o join o.awaitedPrescriptions a where a = p
                and o.status <> com.medizon.domain.OrderStatus.CANCELLED))""")
    long countWithPharmacist();


    /** Approved ones, still shown to their owner, whose last valid day falls in this range (expiry reminders). */
    List<Prescription> findByStatusAndRemovedFalseAndValidUntilBetween(PrescriptionStatus status, java.time.LocalDate from,
                                                                       java.time.LocalDate to);
    List<Prescription> findTop30ByStatusInOrderByReviewedAtDesc(Collection<PrescriptionStatus> statuses);

    /** Files still needed: drafts, pending and approved prescriptions, and ones rejected after {@code since}. */
    @Query("""
            select p.storedFileName from Prescription p where p.removed = false and (p.status in :inUse
              or (p.status = :rejected and (p.reviewedAt is null or p.reviewedAt > :since)))""")
    List<String> fileNamesInUse(@Param("inUse") Collection<PrescriptionStatus> inUse,
                                @Param("rejected") PrescriptionStatus rejected, @Param("since") LocalDateTime since);
}
