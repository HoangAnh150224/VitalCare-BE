package com.vn.vitalcare.module.billing.invoice.api;

import com.vn.vitalcare.module.billing.invoice.api.dto.InvoiceResponse;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;

import com.vn.vitalcare.module.billing.Vnd;
import com.vn.vitalcare.module.billing.sepay.service.BankTransfer;
import com.vn.vitalcare.domain.billing.invoice.InvoiceStatus;
import com.vn.vitalcare.shared.security.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
     * where to transfer the money for it.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.MY_APPOINTMENTS_READ + "')")
    public OwnInvoice get(@PathVariable Long appointmentId) {
        InvoiceResponse invoice = service.ownForAppointment(appointmentId);
        // Where to transfer the money: only while there is something to pay and an account to pay into.
        BankTransfer.Instructions instructions = transfer.enabled() && invoice.status() == InvoiceStatus.UNPAID
                ? transfer.instructionsFor(invoice.id(), Vnd.of(invoice.totalAmount()).longValueExact())
                : null;
        return new OwnInvoice(invoice, instructions);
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
        return new OwnInvoice(invoice, instructions);
    }

    public record OwnInvoice(InvoiceResponse invoice, BankTransfer.Instructions transfer) {
    }
}
