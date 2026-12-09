package com.vn.vitalcare.module.billing.invoice.api;

import com.vn.vitalcare.module.billing.invoice.api.dto.InvoiceResponse;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;

import com.vn.vitalcare.shared.security.Permissions;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer's payment history: {@code /api/my_invoices}, every bill of
 * their account with how each was paid. Pinned to the caller's own profiles.
 */
@RestController
@RequestMapping("/api/my_invoices")
public class MyInvoicesController {

    private final Invoices service;

    public MyInvoicesController(Invoices service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.MY_APPOINTMENTS_READ + "')")
    public List<InvoiceResponse> list() {
        return service.ownAll();
    }
}
