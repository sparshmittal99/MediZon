package com.medizon.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One price a product took, and when (PriceHistoryRecorder): the master price ({@code store} empty), or a store's own
 * OTC price ({@code price} empty when the store went back to the master price). The product page's price history is
 * worked out from these (PriceHistoryService).
 */
@Entity
@Table(name = "price_changes", indexes = @Index(name = "ix_price_changes_medicine", columnList = "medicine_id, changed_at"))
@Getter @Setter @NoArgsConstructor
public class PriceChange {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    private Medicine medicine;

    /** The store whose own price this is; null for the master price. */
    @ManyToOne(fetch = FetchType.LAZY)
    private Store store;

    @Column(precision = 10, scale = 2)
    private BigDecimal price;

    /** The MRP at the time (master price rows only). */
    @Column(precision = 10, scale = 2)
    private BigDecimal mrp;

    @Column(name = "changed_at", nullable = false)
    private LocalDateTime changedAt;

    public PriceChange(Medicine medicine, Store store, BigDecimal price, BigDecimal mrp, LocalDateTime changedAt) {
        this.medicine = medicine;
        this.store = store;
        this.price = price;
        this.mrp = mrp;
        this.changedAt = changedAt;
    }
}
