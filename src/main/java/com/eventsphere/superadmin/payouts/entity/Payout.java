package com.eventsphere.superadmin.payouts.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payouts")
public class Payout {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private String tenantName;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal totalSales;

    @Column(nullable = false)
    private int feePercentage = 5;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal netPayout;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private PayoutStatus status = PayoutStatus.PENDING;

    @Column(nullable = false)
    private LocalDate date;

    @Column(length = 128)
    private String transactionRef;

    @Column(name = "paid_by")
    private UUID paidBy;

    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @Column(name = "payment_reason", length = 500)
    private String paymentReason;

    public enum PayoutStatus {
        PENDING, PAID
    }

    /** Marks the payout as paid together with the evidence for it (Policy 2.4 statement 5). */
    public void markPaid(UUID paidBy, String transactionRef, String paymentReason) {
        this.status = PayoutStatus.PAID;
        this.paidBy = paidBy;
        this.paidAt = LocalDateTime.now();
        this.transactionRef = transactionRef;
        this.paymentReason = paymentReason;
    }
    public UUID getPaidBy() { return paidBy; }
    public String getPaymentReason() { return paymentReason; }
    public LocalDateTime getPaidAt() { return paidAt; }

    // --- Getters & Setters ---

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getTenantName() { return tenantName; }
    public void setTenantName(String tenantName) { this.tenantName = tenantName; }

    public BigDecimal getTotalSales() { return totalSales; }
    public void setTotalSales(BigDecimal totalSales) { this.totalSales = totalSales; }

    public int getFeePercentage() { return feePercentage; }
    public void setFeePercentage(int feePercentage) { this.feePercentage = feePercentage; }

    public BigDecimal getNetPayout() { return netPayout; }
    public void setNetPayout(BigDecimal netPayout) { this.netPayout = netPayout; }

    public PayoutStatus getStatus() { return status; }
    public void setStatus(PayoutStatus status) { this.status = status; }

    public LocalDate getDate() { return date; }
    public void setDate(LocalDate date) { this.date = date; }

    public String getTransactionRef() { return transactionRef; }
    public void setTransactionRef(String transactionRef) { this.transactionRef = transactionRef; }
}
