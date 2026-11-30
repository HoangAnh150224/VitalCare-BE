package com.vn.vitalcare.module.billing.invoice.api;

import com.vn.vitalcare.module.billing.invoice.api.dto.InvoiceResponse;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;
import com.vn.vitalcare.module.billing.invoice.service.RevenueReport;

import com.vn.vitalcare.domain.billing.invoice.PaymentMethod;
import com.vn.vitalcare.module.billing.Vnd;
import com.vn.vitalcare.module.billing.sepay.service.BankTransfer;
import com.vn.vitalcare.domain.billing.invoice.InvoiceStatus;
import com.vn.vitalcare.shared.security.Permissions;
import com.vn.vitalcare.shared.web.ListParams;
import com.vn.vitalcare.shared.web.ListResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /api/invoices} — the clinic's bills, payments taken at the counter, and the revenue report. */
@RestController
@RequestMapping("/api/invoices")
public class InvoiceController {

    private final Invoices service;
    private final BankTransfer transfer;

    public InvoiceController(Invoices service, BankTransfer transfer) {
        this.service = service;
        this.transfer = transfer;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_READ + "')")
    public ResponseEntity<List<InvoiceResponse>> list(@RequestParam MultiValueMap<String, String> query) {
        Page<InvoiceResponse> page = service.list(new ListParams(query));
        return ListResponse.of(page.getContent(), page.getTotalElements());
    }

    /** Before {@code /{id}}, so "report" is not read as an id. */
    @GetMapping("/report")
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_REPORT + "')")
    public RevenueReport report(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.report(from, to);
    }

    /**
     * A visit's examination bill, for the desk to take the fee at check-in
     * (BF-02); issued now for a visit registered before bills came first.
     */
    @GetMapping("/exam")
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_READ + "')")
    public InvoiceResponse examOf(@RequestParam Long appointmentId) {
        return service.examFor(appointmentId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_READ + "')")
    public InvoiceResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    /**
     * Where the patient at the counter transfers the money for this bill: the
     * VietQR details the desk shows. 404 for a bill the caller may not see;
     * {@code null} body (204) when it is settled or no account is set up.
     */
    @GetMapping("/{id}/transfer")
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_READ + "')")
    public ResponseEntity<BankTransfer.Instructions> transferInstructions(@PathVariable Long id) {
        InvoiceResponse invoice = service.get(id);
        if (!transfer.enabled() || invoice.status() != InvoiceStatus.UNPAID) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(transfer.instructionsFor(invoice.id(), Vnd.of(invoice.totalAmount()).longValueExact()));
    }

    @PostMapping("/{id}/payments")
    @PreAuthorize("hasAuthority('" + Permissions.INVOICES_WRITE + "')")
    public InvoiceResponse pay(@PathVariable Long id, @Valid @RequestBody CounterPayment request) {
        return service.payAtCounter(id, request.method());
    }

    /** {@code POST /invoices/{id}/payments}: settled at the counter, in cash or by transfer. */
    public record CounterPayment(@NotNull(message = "Pick how it was paid") PaymentMethod method) {
    }
}
