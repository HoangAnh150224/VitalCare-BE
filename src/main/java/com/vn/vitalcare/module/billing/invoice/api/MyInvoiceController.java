package com.vn.vitalcare.module.billing.invoice.api;

import com.vn.vitalcare.module.billing.invoice.api.dto.InvoiceResponse;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;

import com.vn.vitalcare.module.billing.Vnd;
import com.vn.vitalcare.module.billing.sepay.service.BankTransfer;
import com.vn.vitalcare.domain.billing.invoice.InvoiceStatus;
import com.vn.vitalcare.shared.security.Permissions;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer's own bill, on their appointment: {@code /api/my_appointments/{id}/invoice}.
 * Pinned to the caller's own appointments, whatever the id.
 */
@RestController
@RequestMapping("/api/my_appointments/{appointmentId}/invoice")
public class MyInvoiceController {

    private final Invoices service;
    private final BankTransfer transfer;

    public MyInvoiceController(Invoices service, BankTransfer transfer) {
        this.service = service;
        this.transfer = transfer;
    }

    /**
     * The visit's examination bill (BF-02: paid before the visit queues), and
     * whether it can be paid online here.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.MY_APPOINTMENTS_READ + "')")
    public OwnInvoice get(@PathVariable Long appointmentId) {
        InvoiceResponse invoice = service.ownForAppointment(appointmentId);
        // Where to transfer the money: only while there is something to pay and an account to pay into.
        BankTransfer.Instructions instructions = transfer.enabled() && invoice.status() == InvoiceStatus.UNPAID
                ? transfer.instructionsFor(invoice.id(), Vnd.of(invoice.totalAmount()).longValueExact())
                : null;
        return new OwnInvoice(invoice, service.onlinePaymentEnabled(), instructions);
    }

    /** Starts a VNPay payment: the URL to send the customer to. */
    @PostMapping("/vnpay")
    @PreAuthorize("hasAuthority('" + Permissions.MY_APPOINTMENTS_WRITE + "')")
    public Map<String, String> payOnline(@PathVariable Long appointmentId, HttpServletRequest request) {
        return Map.of("url", service.startVnpay(appointmentId, clientIp(request)));
    }

    /** Every bill of the visit — its examination's, then each ordered service's — each with how to pay it. */
    @GetMapping("/all")
    @PreAuthorize("hasAuthority('" + Permissions.MY_APPOINTMENTS_READ + "')")
    public java.util.List<OwnInvoice> all(@PathVariable Long appointmentId) {
        return service.ownAllForAppointment(appointmentId).stream().map(this::own).toList();
    }

    private OwnInvoice own(InvoiceResponse invoice) {
        BankTransfer.Instructions instructions = transfer.enabled() && invoice.status() == InvoiceStatus.UNPAID
                ? transfer.instructionsFor(invoice.id(), Vnd.of(invoice.totalAmount()).longValueExact())
                : null;
        return new OwnInvoice(invoice, service.onlinePaymentEnabled(), instructions);
    }

    public record OwnInvoice(InvoiceResponse invoice, boolean onlinePayment, BankTransfer.Instructions transfer) {
    }

    /** The first hop of X-Forwarded-For behind a proxy (Railway), else the connection's own address. */
    static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
