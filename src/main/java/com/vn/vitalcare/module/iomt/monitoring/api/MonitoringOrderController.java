package com.vn.vitalcare.module.iomt.monitoring.api;

import com.vn.vitalcare.module.iomt.monitoring.service.MonitoringOrders;

import com.vn.vitalcare.domain.iomt.monitoring.MonitoringOrder;
import com.vn.vitalcare.shared.security.Permissions;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** {@code /api/monitoring_orders} — BF-04 monitoring orders and the patient's consent. */
@RestController
@RequestMapping("/api/monitoring_orders")
public class MonitoringOrderController {

    private final MonitoringOrders orders;

    public MonitoringOrderController(MonitoringOrders orders) {
        this.orders = orders;
    }

    /**
     * Built inside the endpoint's transaction: the patient's name may come from their account, a lazy association,
     * and open-in-view is off (DEF-MON-01).
     */
    public record OrderResponse(Long id, Long customerId, String customerName, Long encounterId, String reason,
                                String decision, String consentNote, String status, OffsetDateTime decidedAt,
                                String orderedByName, OffsetDateTime endedAt, String endNote,
                                int cycleMinutes) {
        static OrderResponse of(MonitoringOrder o) {
            return new OrderResponse(o.getId(), o.getCustomer().getId(), o.getCustomer().getFullName(),
                    o.getEncounter() == null ? null : o.getEncounter().getId(), o.getReason(), o.getDecision(),
                    o.getConsentNote(), o.getStatus(), o.getDecidedAt(), o.getOrderedByName(), o.getEndedAt(),
                    o.getEndNote(), o.getCycleMinutes());
        }
    }

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.MONITORING_ORDERS_READ + "')")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<OrderResponse> forPatient(@RequestParam Long customerId) {
        return orders.forPatient(customerId).stream().map(OrderResponse::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('" + Permissions.MONITORING_ORDERS_WRITE + "')")
    @org.springframework.transaction.annotation.Transactional
    public OrderResponse create(@Valid @RequestBody MonitoringOrders.OrderRequest request) {
        return OrderResponse.of(orders.create(request));
    }

    @PostMapping("/{id}/end")
    @PreAuthorize("hasAuthority('" + Permissions.MONITORING_ORDERS_WRITE + "')")
    @org.springframework.transaction.annotation.Transactional
    public OrderResponse end(@PathVariable Long id, @RequestBody(required = false) Map<String, String> body) {
        return OrderResponse.of(orders.end(id, body == null ? null : body.get("note")));
    }

    public record CycleRequest(Integer cycleMinutes) {
    }

    @PostMapping("/{id}/cycle")
    @PreAuthorize("hasAuthority('" + Permissions.MONITORING_ORDERS_WRITE + "')")
    @org.springframework.transaction.annotation.Transactional
    public OrderResponse cycle(@PathVariable Long id, @RequestBody CycleRequest body) {
        return OrderResponse.of(orders.setCycle(id, body.cycleMinutes()));
    }
}
