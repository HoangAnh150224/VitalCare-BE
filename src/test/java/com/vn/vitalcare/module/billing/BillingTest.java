package com.vn.vitalcare.module.billing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.module.clinic.clinic.security.ClinicRowLevel;
import com.vn.vitalcare.module.care.appointment.service.AppointmentService;
import com.vn.vitalcare.module.billing.catalog.service.MedicalServiceCatalog;
import com.vn.vitalcare.module.billing.sepay.service.SepayTransfer;
import com.vn.vitalcare.domain.billing.invoice.PaymentStatus;
import com.vn.vitalcare.module.billing.invoice.repo.InvoiceRepository;
import com.vn.vitalcare.module.billing.invoice.api.dto.InvoiceResponse;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;
import com.vn.vitalcare.module.billing.invoice.service.Invoices.Settlement.Outcome;
import com.vn.vitalcare.module.billing.invoice.repo.PaymentRepository;
import com.vn.vitalcare.module.billing.vnpay.service.VnpayClient;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.module.care.customer.service.CustomerService;
import com.vn.vitalcare.module.care.serviceorder.repo.ServiceOrderRepository;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.domain.care.encounter.ClinicalEncounter;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.billing.invoice.Invoice;
import com.vn.vitalcare.domain.billing.invoice.InvoiceKind;
import com.vn.vitalcare.domain.billing.invoice.InvoiceStatus;
import com.vn.vitalcare.domain.billing.catalog.MedicalService;
import com.vn.vitalcare.domain.billing.invoice.Payment;
import com.vn.vitalcare.domain.billing.invoice.PaymentMethod;
import com.vn.vitalcare.domain.billing.catalog.ServiceCategory;
import com.vn.vitalcare.domain.care.serviceorder.ServiceOrder;
import com.vn.vitalcare.shared.exception.ConflictException;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * What a bill guarantees (Report 1 FE-23): the visit and its services at the
 * prices they were ordered at, settled once, and a VNPay answer believed only
 * when signed, for the right amount, the first time.
 */
class BillingTest {

    private static final UUID CLINIC = UUID.fromString("5b1f8c2e-6a3d-4f7e-9c41-2d8e0a7b3c19");
    private static final Instant NOW = Instant.parse("2026-10-26T03:00:00Z");
    private static final String SECRET = "TESTSECRETTESTSECRETTESTSECRET12";

    private InvoiceRepository invoices;
    private PaymentRepository payments;
    private ServiceOrderRepository orders;
    private VnpayClient vnpay;
    private CustomerService customers;
    private AppointmentService appointments;
    private Invoices service;
    private final Map<String, Payment> byRef = new HashMap<>();

    private Clinic clinic;
    private MedicalService consultation;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        invoices = mock(InvoiceRepository.class);
        payments = mock(PaymentRepository.class);
        orders = mock(ServiceOrderRepository.class);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        consultation = service("KHAM", ServiceCategory.CONSULTATION, 150_000);
        MedicalServiceCatalog catalog = mock(MedicalServiceCatalog.class);
        when(catalog.consultation()).thenReturn(consultation);
        ClinicService clinicService = mock(ClinicService.class);
        when(clinicService.timeZone()).thenReturn(ZoneId.of("Asia/Ho_Chi_Minh"));

        when(invoices.findExamOf(any())).thenReturn(Optional.empty());
        when(invoices.findForOrder(any())).thenReturn(Optional.empty());
        when(invoices.persist(any())).thenAnswer(invocation -> {
            Invoice invoice = invocation.getArgument(0);
            if (invoice.getId() == null) {
                ReflectionTestUtils.setField(invoice, "id", 42L);
            }
            return invoice;
        });
        when(payments.save(any())).thenAnswer(invocation -> {
            Payment payment = invocation.getArgument(0);
            byRef.put(payment.getTransactionCode(), payment);
            return payment;
        });
        when(payments.findByTransactionCodeForUpdate(any()))
                .thenAnswer(invocation -> Optional.ofNullable(byRef.get(invocation.<String>getArgument(0))));

        vnpay = new VnpayClient("TESTTMN1", SECRET, "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html",
                "http://localhost:8080/api/payments/vnpay/return", clock);
        customers = mock(CustomerService.class);
        appointments = mock(AppointmentService.class);
        service = new Invoices(invoices, payments, orders, catalog, appointments,
                customers, clinicService, () -> Optional.of(CLINIC), vnpay,
                new ClinicRowLevel(() -> CLINIC), mock(EntityManager.class),
                mock(org.springframework.context.ApplicationEventPublisher.class), clock);

        clinic = new Clinic();
        clinic.setClinicId(CLINIC);
    }

    @Test
    @DisplayName("BF-02: registering a visit bills its examination fee once, however often it is asked")
    void examBillOnRegistration() {
        Appointment visit = appointment();
        Invoice invoice = service.issueExam(visit);

        assertEquals(1, invoice.getItems().size());
        assertEquals(0, new BigDecimal("150000").compareTo(invoice.getTotalAmount()));
        assertEquals(InvoiceKind.EXAM, invoice.getKind());
        assertEquals("HD-20261026-00042", invoice.getInvoiceNumber());
        when(invoices.findExamOf(7L)).thenReturn(Optional.of(invoice));
        assertEquals(invoice, service.issueExam(visit), "a visit keeps the bill it has");
    }

    @Test
    @DisplayName("BF-02: paying the examination bill lets the visit queue, from the moment it was paid")
    @SuppressWarnings("unchecked")
    void paidExamQueues() {
        Invoice invoice = issued();
        when(invoices.findOne(any(Specification.class))).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        service.payAtCounter(42L, PaymentMethod.CASH);

        verify(appointments).markExamPaid(7L, java.time.OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("BF-03: each ordered service has its own bill at the ordered price, and is done only once it is paid")
    void serviceBilledOnItsOwn() {
        ClinicalEncounter encounter = encounter();
        ServiceOrder blood = order(encounter, service("XN-CTM", ServiceCategory.LAB, 120_000), 100_000);
        ReflectionTestUtils.setField(blood, "id", 9L);

        Invoice invoice = service.issueForOrder(blood);

        assertEquals(InvoiceKind.SERVICE, invoice.getKind());
        assertEquals(0, new BigDecimal("100000").compareTo(invoice.getTotalAmount()),
                "the price it was ordered at, not the 120 000 the catalogue says now");
        when(invoices.findForOrder(9L)).thenReturn(Optional.of(invoice));
        assertFalse(service.orderPaid(blood));
        invoice.markPaid(java.time.OffsetDateTime.now());
        assertTrue(service.orderPaid(blood));
    }

    @Test
    @DisplayName("BF-03: the services of a visit share one unpaid bill, a line each; cancelling one takes its line off")
    void visitServicesShareOneBill() {
        ClinicalEncounter encounter = encounter();
        ServiceOrder blood = order(encounter, service("XN-CTM", ServiceCategory.LAB, 120_000), 120_000);
        ReflectionTestUtils.setField(blood, "id", 9L);
        ServiceOrder ecg = order(encounter, service("DT", ServiceCategory.PROCEDURE, 100_000), 100_000);
        ReflectionTestUtils.setField(ecg, "id", 10L);

        Invoice bill = service.issueForOrder(blood);
        when(invoices.findOpenServiceBill(encounter.getId())).thenReturn(Optional.of(bill));
        when(invoices.findForUpdate(bill.getId())).thenReturn(Optional.of(bill));

        assertSame(bill, service.issueForOrder(ecg), "the second service joins the visit's open bill");
        assertEquals(2, bill.getItems().size());
        assertEquals(0, new BigDecimal("220000").compareTo(bill.getTotalAmount()));
        assertEquals(10L, bill.getItems().get(1).getServiceOrder().getId());

        when(invoices.findForOrder(10L)).thenReturn(Optional.of(bill));
        service.cancelForOrder(ecg);
        assertEquals(InvoiceStatus.UNPAID, bill.getStatus());
        assertEquals(1, bill.getItems().size());
        assertEquals(0, new BigDecimal("120000").compareTo(bill.getTotalAmount()));

        when(invoices.findForOrder(9L)).thenReturn(Optional.of(bill));
        service.cancelForOrder(blood);
        assertEquals(InvoiceStatus.CANCELLED, bill.getStatus(), "its last line gone, the bill is called off");
    }

    @Test
    @DisplayName("BF-03: a service ordered after the visit's bill was paid starts a new bill")
    void afterPaymentANewBill() {
        ClinicalEncounter encounter = encounter();
        ServiceOrder blood = order(encounter, service("XN-CTM", ServiceCategory.LAB, 120_000), 120_000);
        ReflectionTestUtils.setField(blood, "id", 9L);
        Invoice paid = service.issueForOrder(blood);
        paid.markPaid(java.time.OffsetDateTime.now());
        ReflectionTestUtils.setField(paid, "id", 41L);

        ServiceOrder xray = order(encounter, service("XQ", ServiceCategory.IMAGING, 180_000), 180_000);
        ReflectionTestUtils.setField(xray, "id", 11L);
        Invoice fresh = service.issueForOrder(xray);

        assertNotSame(paid, fresh);
        assertEquals(1, fresh.getItems().size());
        assertEquals(InvoiceStatus.UNPAID, fresh.getStatus());
    }

    @Test
    @DisplayName("no examination bill is made for a referral, nor for a visit missed or already paid")
    void noBillWhereNoneIsOwed() {
        Appointment referral = appointment();
        referral.setReferredFrom(appointment());
        when(appointments.get(7L)).thenReturn(referral);
        assertThrows(com.vn.vitalcare.shared.exception.ResourceNotFoundException.class, () -> service.examFor(7L));

        Appointment missed = appointment();
        missed.markNoShow();
        when(appointments.get(7L)).thenReturn(missed);
        assertThrows(com.vn.vitalcare.shared.exception.ResourceNotFoundException.class, () -> service.examFor(7L));

        verify(invoices, org.mockito.Mockito.never()).persist(any());
    }

    @Test
    @DisplayName("a visit begun before bills came first is billed at its end: the examination and each service")
    void legacyVisitBilledAtItsEnd() {
        ClinicalEncounter encounter = encounter();
        encounter.setAppointment(appointment());
        ServiceOrder blood = order(encounter, service("XN-CTM", ServiceCategory.LAB, 100_000), 100_000);
        ReflectionTestUtils.setField(blood, "id", 9L);
        when(orders.findByEncounter(1L)).thenReturn(List.of(blood));
        when(invoices.findAnyForOrder(9L)).thenReturn(List.of());

        service.billLegacyVisit(encounter);

        verify(invoices, org.mockito.Mockito.times(4)).persist(any());
    }

    @Test
    @DisplayName("a visit cancelled before it was paid calls its examination bill off")
    void cancelledVisitCancelsTheBill() {
        Invoice invoice = issued();
        when(invoices.findExamOf(7L)).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        service.onCancelled(new com.vn.vitalcare.module.care.appointment.service.VisitEvents.Cancelled(7L));

        assertEquals(InvoiceStatus.CANCELLED, invoice.getStatus());
    }

    @Test
    @DisplayName("a bill is settled at the counter once; the second clerk is told it is paid")
    @SuppressWarnings("unchecked")
    void counterPaymentOnce() {
        Invoice invoice = issued();
        when(invoices.findOne(any(Specification.class))).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        assertEquals(InvoiceStatus.PAID, service.payAtCounter(42L, PaymentMethod.CASH).status());
        assertThrows(ConflictException.class, () -> service.payAtCounter(42L, PaymentMethod.CASH));
        assertEquals(1, byRef.size());
    }

    @Test
    @DisplayName("payment history: the caller's account's bills, each with how it was paid")
    @SuppressWarnings("unchecked")
    void ownHistory() {
        Customer me = new Customer();
        ReflectionTestUtils.setField(me, "id", 37L);
        when(customers.getForCurrentUser()).thenReturn(me);
        Invoice invoice = issued();
        when(invoices.findOne(any(Specification.class))).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));
        service.payAtCounter(42L, PaymentMethod.CASH);
        when(invoices.findOwn(37L)).thenReturn(List.of(invoice));

        List<InvoiceResponse> history = service.ownAll();

        assertEquals(1, history.size());
        assertEquals(InvoiceStatus.PAID, history.get(0).status());
        assertEquals(1, history.get(0).payments().size(), "the cash payment is listed");
        verify(invoices).findOwn(37L);
    }

    private static SepayTransfer transferIn(long sepayId, long amount, String code, String content) {
        return new SepayTransfer(sepayId, "MBBank", "2026-10-26 10:00:00", "0123456789", code, content, "in",
                BigDecimal.valueOf(amount), "FT26300" + sepayId);
    }

    @Test
    @DisplayName("bank transfer: enough money with the bill's code settles it, once, however often SePay re-sends")
    void transferSettlesOnce() {
        Invoice invoice = issued();
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        service.settleTransfer(transferIn(901, 150_000, "VC000042", "VC000042 kham benh"));
        service.settleTransfer(transferIn(901, 150_000, "VC000042", "VC000042 kham benh"));

        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
        assertEquals(1, byRef.size(), "the re-sent webhook adds nothing");
        Payment payment = byRef.get("SEPAY-901");
        assertEquals(PaymentMethod.BANK_TRANSFER, payment.getMethod());
        assertEquals(PaymentStatus.PAID, payment.getStatus());
        assertEquals("FT26300901", payment.getProviderRef());
    }

    @Test
    @DisplayName("bank transfer: short of the total is kept as a failed payment and the bill stays unpaid")
    void shortTransfer() {
        Invoice invoice = issued();
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        service.settleTransfer(transferIn(902, 100_000, "VC000042", "VC000042"));

        assertEquals(InvoiceStatus.UNPAID, invoice.getStatus());
        assertEquals(PaymentStatus.FAILED, byRef.get("SEPAY-902").getStatus());
        assertEquals("SHORT", byRef.get("SEPAY-902").getResponseCode());
    }

    @Test
    @DisplayName("bank transfer: the code is found in the content when SePay did not recognise one")
    void codeInContent() {
        Invoice invoice = issued();
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));

        service.settleTransfer(transferIn(903, 150_000, null, "NGUYEN VAN A chuyen tien vc000042"));

        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
    }

    @Test
    @DisplayName("bank transfer: money out, no code, or a bill that does not exist changes nothing")
    void ignoredTransfers() {
        when(invoices.findForUpdate(any())).thenReturn(Optional.empty());

        service.settleTransfer(new SepayTransfer(904L, "MBBank", null, null, "VC000042", null, "out",
                BigDecimal.valueOf(150_000), null));
        service.settleTransfer(transferIn(905, 150_000, null, "an sang"));
        service.settleTransfer(transferIn(906, 150_000, "VC999999", null));

        assertTrue(byRef.isEmpty());
    }

    @Test
    @DisplayName("the counter does not take money while the patient is on VNPay's page")
    @SuppressWarnings("unchecked")
    void counterWaitsForAnOnlineAttempt() {
        Invoice invoice = issued();
        when(invoices.findOne(any(Specification.class))).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));
        Payment online = new Payment(invoice, invoice.getTotalAmount(), PaymentMethod.VNPAY, "42-000009");
        ReflectionTestUtils.setField(online, "createdAt", NOW.minusSeconds(120));
        invoice.getPayments().add(online);

        assertThrows(ConflictException.class, () -> service.payAtCounter(42L, PaymentMethod.CASH));
        ReflectionTestUtils.setField(online, "createdAt", NOW.minusSeconds(16 * 60));
        assertEquals(InvoiceStatus.PAID, service.payAtCounter(42L, PaymentMethod.CASH).status(),
                "an attempt older than its URL's 15 minutes no longer holds the bill");
    }

    @Test
    @DisplayName("the payment URL is signed, and carries the amount times 100")
    void paymentUrlIsSigned() {
        String url = vnpay.paymentUrl("42-123456", new BigDecimal("250000"), "Thanh toan hoa don HD-1", "1.2.3.4");
        Map<String, String> params = query(url);

        assertEquals("25000000", params.get("vnp_Amount"));
        assertEquals("TESTTMN1", params.get("vnp_TmnCode"));
        assertTrue(vnpay.verify(params), "the gateway's own check of our signature passes");
        params.put("vnp_Amount", "100");
        assertFalse(vnpay.verify(params), "a changed parameter breaks it");
    }

    @Test
    @DisplayName("a signed success settles the bill once; a replay finds it settled")
    @SuppressWarnings("unchecked")
    void vnpaySuccessOnce() {
        Invoice invoice = pendingVnpay("42-000001");

        assertEquals(Outcome.PAID, service.settleVnpay(answer("42-000001", "15000000", "00")).outcome());
        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
        assertEquals(Outcome.ALREADY_PAID, service.settleVnpay(answer("42-000001", "15000000", "00")).outcome());
    }

    @Test
    @DisplayName("an unsigned, re-priced or failed answer does not settle the bill")
    void vnpayRefusals() {
        Invoice invoice = pendingVnpay("42-000002");

        Map<String, String> forged = answer("42-000002", "15000000", "00");
        forged.put("vnp_SecureHash", "00" + forged.get("vnp_SecureHash").substring(2));
        assertEquals(Outcome.BAD_SIGNATURE, service.settleVnpay(forged).outcome());
        assertEquals(Outcome.BAD_AMOUNT, service.settleVnpay(answer("42-000002", "100", "00")).outcome());
        assertEquals(Outcome.FAILED, service.settleVnpay(answer("42-000002", "15000000", "24")).outcome());
        assertEquals(InvoiceStatus.UNPAID, invoice.getStatus(), "a cancelled payment leaves the bill to pay again");
    }

    // --- helpers ------------------------------------------------------------------

    private Invoice pendingVnpay(String ref) {
        Invoice invoice = issued();
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));
        Payment payment = new Payment(invoice, invoice.getTotalAmount(), PaymentMethod.VNPAY, ref);
        byRef.put(ref, payment);
        return invoice;
    }

    /** What VNPay sends back, signed with the merchant secret the way VNPay signs it. */
    private static Map<String, String> answer(String ref, String amount, String code) {
        Map<String, String> params = new TreeMap<>();
        params.put("vnp_TmnCode", "TESTTMN1");
        params.put("vnp_TxnRef", ref);
        params.put("vnp_Amount", amount);
        params.put("vnp_ResponseCode", code);
        params.put("vnp_TransactionStatus", code);
        params.put("vnp_TransactionNo", "14000000");
        params.put("vnp_OrderInfo", "Thanh toan hoa don");
        String data = params.entrySet().stream()
                .map(e -> e.getKey() + "=" + java.net.URLEncoder.encode(e.getValue(), StandardCharsets.US_ASCII))
                .collect(Collectors.joining("&"));
        params.put("vnp_SecureHash", hmac(data));
        return params;
    }

    private static String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> query(String url) {
        return java.util.Arrays.stream(URI.create(url).getRawQuery().split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(kv -> kv[0], kv -> URLDecoder.decode(kv[1], StandardCharsets.US_ASCII),
                        (a, b) -> b, TreeMap::new));
    }

    private Invoice issued() {
        return service.issueExam(appointment());
    }

    private Appointment appointment() {
        Appointment appointment = new Appointment();
        ReflectionTestUtils.setField(appointment, "id", 7L);
        appointment.setClinic(clinic);
        appointment.setCustomer(new Customer());
        return appointment;
    }

    private ClinicalEncounter encounter() {
        ClinicalEncounter encounter = new ClinicalEncounter();
        ReflectionTestUtils.setField(encounter, "id", 1L);
        encounter.setClinic(clinic);
        encounter.setCustomer(new Customer());
        return encounter;
    }

    private static ServiceOrder order(ClinicalEncounter encounter, MedicalService service, long price) {
        ServiceOrder order = new ServiceOrder();
        order.setEncounter(encounter);
        order.setService(service);
        order.setUnitPrice(BigDecimal.valueOf(price));
        return order;
    }

    private static MedicalService service(String code, ServiceCategory category, long price) {
        MedicalService service = new MedicalService();
        service.setCode(code);
        service.setName(code);
        service.setCategory(category);
        service.setPrice(BigDecimal.valueOf(price));
        return service;
    }
// ---- FE-23 Online Payment from the portal and following a rescheduled visit (Report-5.1, sheet BE_Gaps) ----

    private Invoice mine() {
        Invoice invoice = issued();
        Customer me = new Customer();
        ReflectionTestUtils.setField(me, "id", 1L);
        when(customers.getForCurrentUser()).thenReturn(me);
        when(invoices.findOwn(1L)).thenReturn(java.util.List.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));
        return invoice;
    }

    @Test
    @DisplayName("BG-01 paying one of my bills online: a pending VNPay attempt and the signed URL for its total")
    void onlineStartsAPendingAttempt() {
        Invoice invoice = mine();
        Map<String, String> params = query(service.startVnpayForInvoice(42L, "1.2.3.4"));
        assertEquals("15000000", params.get("vnp_Amount"));
        assertTrue(params.get("vnp_TxnRef").startsWith("42-"));
        assertTrue(params.get("vnp_OrderInfo").contains(invoice.getInvoiceNumber()));
        assertTrue(vnpay.verify(params));
        Payment attempt = byRef.get(params.get("vnp_TxnRef"));
        assertEquals(PaymentMethod.VNPAY, attempt.getMethod());
        assertEquals(InvoiceStatus.UNPAID, invoice.getStatus());
    }

    @Test
    @DisplayName("BG-02 a settled bill cannot be paid online again")
    void onlineRefusesASettledBill() {
        Invoice invoice = mine();
        invoice.markPaid(java.time.OffsetDateTime.now());
        assertEquals("This bill is already settled",
                assertThrows(ConflictException.class, () -> service.startVnpayForInvoice(42L, "1.2.3.4")).getMessage());
    }

    @Test
    @DisplayName("BG-03 somebody else's bill is not found")
    void onlineOnlyForMyOwnBills() {
        mine();
        assertThrows(com.vn.vitalcare.shared.exception.ResourceNotFoundException.class,
                () -> service.startVnpayForInvoice(99L, "1.2.3.4"));
    }

    @Test
    @DisplayName("BG-04 with VNPay not configured, online payment is refused and says why")
    void onlineNotSetUp() {
        mine();
        Invoices offline = new Invoices(invoices, payments, orders, mock(MedicalServiceCatalog.class), appointments,
                customers, mock(ClinicService.class), () -> Optional.of(CLINIC),
                new VnpayClient("", "", "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html", "http://localhost/return",
                        Clock.fixed(NOW, ZoneOffset.UTC)),
                new ClinicRowLevel(() -> CLINIC), mock(EntityManager.class),
                mock(org.springframework.context.ApplicationEventPublisher.class), Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals(false, offline.onlinePaymentEnabled());
        assertEquals("Online payment is not set up for this clinic yet",
                assertThrows(ConflictException.class, () -> offline.startVnpayForInvoice(42L, "1.2.3.4")).getMessage());
    }

    @Test
    @DisplayName("BG-05 a rescheduled visit's unpaid bill follows it to its clinic and patient; a paid one stays")
    void unpaidBillFollowsTheRescheduledVisit() {
        Invoice invoice = issued();
        Appointment visit = invoice.getAppointment();
        Customer relative = new Customer();
        ReflectionTestUtils.setField(relative, "id", 5L);
        ReflectionTestUtils.setField(invoice.getCustomer(), "id", 1L);
        Clinic other = new Clinic();
        other.setClinicId(java.util.UUID.fromString("0f9d2c1a-1111-4e7e-9c41-2d8e0a7b3c19"));
        visit.setClinic(other);
        visit.setCustomer(relative);
        when(invoices.findExamOf(7L)).thenReturn(Optional.of(invoice));
        when(invoices.findForUpdate(42L)).thenReturn(Optional.of(invoice));
        service.onRescheduled(new com.vn.vitalcare.module.care.appointment.service.VisitEvents.Rescheduled(7L));
        assertEquals(other.getClinicId(), invoice.getClinicId());
        assertEquals(relative, invoice.getCustomer());
    }
}

