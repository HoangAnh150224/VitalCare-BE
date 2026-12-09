package com.vn.vitalcare.it;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

/**
 * FE-12 Invoices and FE-23 Online Payment / Clinic Payment Confirmation / Revenue Report end to end: the exam-fee
 * bill of a booking, payment at the counter (InvoiceController), the bank's webhook (SepayController, HMAC-SHA256
 * signed) settling a bill exactly once, and the revenue report.
 * SePay is the outside system here: the test signs its calls with a test secret as it would.
 */
@TestPropertySource(properties = "app.sepay.secret=it-sepay-secret")
class BillingIT extends CommittedIntegrationTest {

    private String desk;

    @BeforeEach
    void staff() throws Exception {
        freshDoctor();
        desk = tokenOf(DESK_1);
    }

    private record Bill(String phone, String token, Long visit, Long invoice) {
    }

    /** A patient booked today: the exam-fee bill exists, unpaid. */
    private Bill bill() throws Exception {
        String phone = newPhone();
        patient(phone);
        String own = tokenFor(phone, "Passw0rd!");
        Long visit = Long.valueOf(json(callJson(own, post("/api/my_appointments"), """
                {"clinicId":"%s","appointmentDate":"%s","reason":"Khám tim","department":"Tim mạch"}""".formatted(CLINIC_1, TODAY))
                .andExpect(status().isCreated()), "$.id"));
        Long invoice = Long.valueOf(json(call(desk, get("/api/invoices/exam").param("appointmentId", visit.toString()))
                .andExpect(status().isOk()), "$.id"));
        return new Bill(phone, own, visit, invoice);
    }

    private int payments(Long invoice) {
        return count("select count(*) from payment where invoice_id = ? and status = 'PAID'", invoice);
    }

    @Test
    void bil01_bookingCreatesTheExamFeeBillSeenByDeskAndPatient() throws Exception {
        Bill b = bill();
        call(desk, get("/api/invoices/" + b.invoice())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("unpaid"))
                .andExpect(jsonPath("$.totalAmount").value(150000.0));
        call(b.token(), get("/api/my_appointments/" + b.visit() + "/invoice")).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoice.id").value(b.invoice()));
        call(b.token(), get("/api/my_invoices")).andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(b.invoice().intValue())));
    }

    /** Clinic Payment Confirmation: paid once at the counter; a second cashier is told it is already paid. */
    @Test
    void bil02_counterPaymentOnce() throws Exception {
        Bill b = bill();
        callJson(desk, post("/api/invoices/" + b.invoice() + "/payments"), "{\"method\":\"CASH\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("paid"));
        callJson(desk, post("/api/invoices/" + b.invoice() + "/payments"), "{\"method\":\"CASH\"}").andExpect(status().isConflict());
        assertEquals(1, payments(b.invoice()));
        callJson(desk, post("/api/invoices/" + b.invoice() + "/payments"), "{}").andExpect(status().isUnprocessableContent());
    }

    // ---------------------------------------------------------------- SePay (bank transfer)
    private static String hmac(String algorithm, String secret, String text) throws Exception {
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm));
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }

    private org.springframework.test.web.servlet.ResultActions sepay(String body, String secret) throws Exception {
        String ts = String.valueOf(java.time.Instant.now().getEpochSecond());
        return mvc.perform(post("/api/payments/sepay/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-SePay-Timestamp", ts).header("X-SePay-Signature", "sha256=" + hmac("HmacSHA256", secret, ts + "." + body))
                .content(body));
    }

    private static String transfer(long id, Long invoice, int amount) {
        return """
                {"id":%d,"gateway":"MBBank","transactionDate":"2026-11-22 10:00:00","accountNumber":"0123456789",
                 "code":null,"content":"THANH TOAN VC%06d","transferType":"in","transferAmount":%d,"referenceCode":"FT%d"}"""
                .formatted(id, invoice, amount, id);
    }

    /** The bank's webhook, signed by SePay, settles the bill once even when SePay sends it again. */
    @Test
    void bil03_signedTransferSettlesTheBillOnce() throws Exception {
        Bill b = bill();
        long id = System.nanoTime() % 1_000_000_000L;
        sepay(transfer(id, b.invoice(), 150000), "it-sepay-secret").andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        sepay(transfer(id, b.invoice(), 150000), "it-sepay-secret").andExpect(status().isOk());
        assertEquals("PAID", jdbc.queryForObject("select status from invoice where id = ?", String.class, b.invoice()));
        assertEquals(1, payments(b.invoice()));
        call(b.token(), get("/api/my_appointments/" + b.visit())).andExpect(jsonPath("$.paidAt").isNotEmpty());
    }

    @Test
    void bil04_transferShortOfTheTotalLeavesTheBillUnpaid() throws Exception {
        Bill b = bill();
        sepay(transfer(System.nanoTime() % 1_000_000_000L, b.invoice(), 100000), "it-sepay-secret").andExpect(status().isOk());
        assertEquals("UNPAID", jdbc.queryForObject("select status from invoice where id = ?", String.class, b.invoice()));
        assertEquals(0, payments(b.invoice()));
    }

    /** Anyone can reach the webhook; without SePay's signature it is refused and nothing changes. */
    @Test
    void bil05_unsignedWebhookIsRefused() throws Exception {
        Bill b = bill();
        sepay(transfer(System.nanoTime() % 1_000_000_000L, b.invoice(), 150000), "not-the-secret")
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.success").value(false));
        assertEquals("UNPAID", jdbc.queryForObject("select status from invoice where id = ?", String.class, b.invoice()));
    }

    /** Revenue Report: the clinic administrator's, up to a year at a time. */
    @Test
    void bil08_revenueReportCountsTheDaysTakings() throws Exception {
        Bill b = bill();
        callJson(desk, post("/api/invoices/" + b.invoice() + "/payments"), "{\"method\":\"CASH\"}").andExpect(status().isOk());
        String report = call(tokenOf(CLINIC_ADMIN_1), get("/api/invoices/report").param("from", TODAY.toString()).param("to", TODAY.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(report.contains(TODAY.toString()), report);
        call(tokenOf(CLINIC_ADMIN_1), get("/api/invoices/report").param("from", TODAY.minusYears(2).toString()).param("to", TODAY.toString()))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void bil09_onlyBillingStaffReachInvoices() throws Exception {
        Bill b = bill();
        call(b.token(), get("/api/invoices/" + b.invoice())).andExpect(status().isForbidden());
        call(desk, get("/api/invoices/report").param("from", TODAY.toString()).param("to", TODAY.toString())).andExpect(status().isForbidden());
        call(tokenOf(DESK_2), get("/api/invoices/" + b.invoice())).andExpect(status().isNotFound());
    }
}
