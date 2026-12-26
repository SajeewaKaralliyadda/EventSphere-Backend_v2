package com.eventsphere.superadmin.payouts.web;

import com.eventsphere.superadmin.payouts.entity.Payout;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

public class PayoutDto {
    private UUID id;
    private String tenant;
    private BigDecimal totalSales;
    private int feePercentage;
    private BigDecimal platformFee;
    private BigDecimal netPayout;
    private String status;
    private LocalDate date;
    private String transactionRef;
    private UUID paidBy;
    private LocalDateTime paidAt;
    private String paymentReason;

    // Builder-style static factory
    public static PayoutDto from(Payout p) {
        PayoutDto dto = new PayoutDto();
        dto.setId(p.getId());
        dto.setTenant(p.getTenantName());
        dto.setTotalSales(p.getTotalSales());
        dto.setFeePercentage(p.getFeePercentage());
        dto.setPlatformFee(p.getTotalSales().subtract(p.getNetPayout()));
        dto.setNetPayout(p.getNetPayout());
        dto.setStatus(p.getStatus().name());
        dto.setDate(p.getDate());
        dto.setTransactionRef(p.getTransactionRef());
        dto.paidBy = p.getPaidBy();
        dto.paidAt = p.getPaidAt();
        dto.paymentReason = p.getPaymentReason();
        return dto;
    }

    public UUID getPaidBy() { return paidBy; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public String getPaymentReason() { return paymentReason; }

    // --- Getters & Setters ---
    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getTenant() { return tenant; }
    public void setTenant(String tenant) { this.tenant = tenant; }

    public BigDecimal getTotalSales() { return totalSales; }
    public void setTotalSales(BigDecimal totalSales) { this.totalSales = totalSales; }

    public int getFeePercentage() { return feePercentage; }
    public void setFeePercentage(int feePercentage) { this.feePercentage = feePercentage; }

    public BigDecimal getPlatformFee() { return platformFee; }
    public void setPlatformFee(BigDecimal platformFee) { this.platformFee = platformFee; }

    public BigDecimal getNetPayout() { return netPayout; }
    public void setNetPayout(BigDecimal netPayout) { this.netPayout = netPayout; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public LocalDate getDate() { return date; }
    public void setDate(LocalDate date) { this.date = date; }

    public String getTransactionRef() { return transactionRef; }
    public void setTransactionRef(String transactionRef) { this.transactionRef = transactionRef; }
}
