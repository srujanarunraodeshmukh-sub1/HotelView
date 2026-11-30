package com.raghunath.hotelview.dto.restaurantandinstant;

import lombok.Builder;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Builder
public class DeliverySummaryDTO {
    private String id;
    private String orderType;
    private String customerName;
    private String customerMobile;
    private Double totalPayable;
    private LocalDateTime checkoutAt;
    private String checkoutBy;
    private Double paidAmount;
    private Double pendingAmount;
    private String creditBillId;
}