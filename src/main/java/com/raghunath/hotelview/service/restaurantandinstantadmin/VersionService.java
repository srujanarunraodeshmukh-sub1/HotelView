package com.raghunath.hotelview.service.restaurantandinstantadmin;

import com.raghunath.hotelview.entity.restaurantandinstant.KitchenOrder;
import com.raghunath.hotelview.entity.restaurantandinstant.RestaurantTable;
import com.raghunath.hotelview.entity.restaurantandinstant.SystemVersion;
import com.raghunath.hotelview.repository.restaurantandinstant.KitchenOrderRepository;
import com.raghunath.hotelview.repository.restaurantandinstant.TableRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
public class VersionService {

    private final MongoTemplate mongoTemplate;
    private final TableRepository tableRepository;
    private final KitchenOrderRepository kitchenOrderRepository;

    // ── Bump Methods ──────────────────────────────────────
    public void bumpSales(String hotelId) {
        update(hotelId, "salesVersion");
    }

    public long bumpSalesAndGet(String hotelId) {
        LocalDateTime now = LocalDateTime.now();
        long version = toEpochMilli(now);
        mongoTemplate.upsert(
                new Query(Criteria.where("hotelId").is(hotelId)),
                new Update()
                        .set("salesVersion", version)
                        .set("lastUpdated", now),
                SystemVersion.class
        );
        return version;
    }

    public void bumpTables(String hotelId) {
        update(hotelId, "tableVersion");
    }

    public void bumpMenu(String hotelId) {
        update(hotelId, "menuVersion");
    }

    public void bumpEmployee(String hotelId) {
        update(hotelId, "employeeVersion");
    }

    public void bumpKitchen(String hotelId) {
        update(hotelId, "kitchenVersion");
    }

    private void update(String hotelId, String field) {
        LocalDateTime now = LocalDateTime.now();
        mongoTemplate.upsert(
                new Query(Criteria.where("hotelId").is(hotelId)),
                new Update()
                        .set(field, toEpochMilli(now)) // ✅ Store as timestamp
                        .set("lastUpdated", now),
                SystemVersion.class
        );
    }

    // ── Version as Timestamp (milliseconds) ──────────────
    public long getSalesVersion(String hotelId) {
        return getTimestamp(hotelId, "salesVersion");
    }

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter VERSION_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    public static String formatVersion(long epochMillis) {
        if (epochMillis <= 0) return null;
        return Instant.ofEpochMilli(epochMillis).atZone(IST).format(VERSION_FORMAT);
    }

    public long getTableVersion(String hotelId) {
        return getTimestamp(hotelId, "tableVersion");
    }

    public long getMenuVersion(String hotelId) {
        return getTimestamp(hotelId, "menuVersion");
    }

    public long getEmployeeVersion(String hotelId) {
        return getTimestamp(hotelId, "employeeVersion");
    }

    public long getKitchenVersion(String hotelId) {
        return getTimestamp(hotelId, "kitchenVersion");
    }

    private long getTimestamp(String hotelId, String field) {
        SystemVersion sv = mongoTemplate.findOne(
                new Query(Criteria.where("hotelId").is(hotelId)),
                SystemVersion.class);
        if (sv == null) return 0L;
        return switch (field) {
            case "salesVersion" ->
                    sv.getSalesVersion() != null ? sv.getSalesVersion() : 0L;
            case "tableVersion" ->
                    sv.getTableVersion() != null ? sv.getTableVersion() : 0L;
            case "menuVersion" ->
                    sv.getMenuVersion() != null ? sv.getMenuVersion() : 0L;
            case "employeeVersion" ->
                    sv.getEmployeeVersion() != null ? sv.getEmployeeVersion() : 0L;
            case "kitchenVersion" ->
                    sv.getKitchenVersion() != null ? sv.getKitchenVersion() : 0L;
            default -> 0L;
        };
    }

    // ── Count Helpers ─────────────────────────────────────
    public long getTableCount(String hotelId) {
        return tableRepository.countByHotelId(hotelId);
    }

    public long getKitchenOrderCount(String hotelId, String tableName) {
        return kitchenOrderRepository
                .countByHotelIdAndTableNameAndStatusNot(
                        hotelId, tableName, "PAID");
    }

    // ── Delta Helpers ─────────────────────────────────────
    public List<RestaurantTable> getTablesDeltaSince(
            String hotelId, LocalDateTime since) {
        return tableRepository.findByHotelIdAndUpdatedAtAfter(hotelId, since);
    }

    public List<KitchenOrder> getKitchenDeltaSince(
            String hotelId, String tableName, LocalDateTime since) {
        return kitchenOrderRepository
                .findByHotelIdAndTableNameAndUpdatedAtAfterOrderByCreatedDateDescCreatedTimeDesc(
                        hotelId, tableName, since);
    }

    // ── Helper ────────────────────────────────────────────
    private long toEpochMilli(LocalDateTime ldt) {
        return ldt.atZone(ZoneId.of("Asia/Kolkata"))
                .toInstant()
                .toEpochMilli();
    }
}