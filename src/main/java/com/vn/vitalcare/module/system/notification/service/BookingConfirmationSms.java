package com.vn.vitalcare.module.system.notification.service;

import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.care.appointment.service.VisitEvents;
import com.vn.vitalcare.module.care.registration.service.SmsGateSender;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import com.vn.vitalcare.shared.phone.PhoneNumbers;
import java.text.Normalizer;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * BR-12: a visit booked online is confirmed by SMS — its day, number, code
 * and whether the fee is paid — tried up to three more times when the
 * provider fails, then logged; the confirmation in the app
 * ({@link VisitNotifications#onRegistered}) is there either way.
 *
 * <p>Sent through the SMS gateway ({@link SmsGateSender}); without one (development) the text goes to the log.
 * Walk-ins are not texted: they are at the desk, checked in, when it commits.
 */
@Component
public class BookingConfirmationSms {

    private static final Logger log = LoggerFactory.getLogger(BookingConfirmationSms.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    /** The first send and BR-12's three more. */
    static final int ATTEMPTS = 4;

    private final AppointmentRepository appointments;
    private final ObjectProvider<SmsGateSender> gateway;
    private final Duration retryAfter;

    public BookingConfirmationSms(AppointmentRepository appointments, ObjectProvider<SmsGateSender> gateway,
                                  @Value("${app.sms.booking-retry-after:5s}") Duration retryAfter) {
        this.appointments = appointments;
        this.gateway = gateway;
        this.retryAfter = retryAfter;
    }

    /** After the booking commits: a rolled-back one is never confirmed. */
    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public void onRegistered(VisitEvents.Registered event) {
        Appointment visit = appointments.findForNotice(event.appointmentId()).orElse(null);
        // To whoever booked it: the account, also when the visit is a relative's (who may have no number).
        String phone = visit == null ? null : accountOf(visit).getPhone();
        if (visit == null || visit.getStatus() != AppointmentStatus.BOOKED || phone == null) {
            return;
        }
        String text = text(visit);
        Thread.ofVirtual().name("booking-sms").start(() -> send(phone, text));
    }

    String text(Appointment visit) {
        String date = DAY.format(visit.getAppointmentDate());
        String number = visit.getQueueNumber() == null ? "-" : String.valueOf(visit.getQueueNumber());
        String payment = visit.getPaidAt() != null ? "da thanh toan" : "chua thanh toan";
        String body = "VitalCare: {owner} dang ky kham thanh cong cho {patient} ngay {date}, STT {number}, "
                + "ma {code}. Phi kham: {payment}.";
        return names(body, visit).replace("{date}", date).replace("{number}", number)
                .replace("{code}", visit.getBookingCode()).replace("{payment}", payment);
    }

    /** The account a visit belongs to: the relative's guardian, else the patient themself. */
    static Customer accountOf(Appointment visit) {
        Customer patient = visit.getCustomer();
        return patient.getGuardian() != null ? patient.getGuardian() : patient;
    }

    /** {@code {owner}} and {@code {patient}}, without accents: an accented SMS holds 70 characters, not 160. */
    static String names(String body, Appointment visit) {
        return body.replace("{owner}", plain(accountOf(visit).getFullName()))
                .replace("{patient}", plain(visit.getCustomer().getFullName()));
    }

    /** "Nguyễn Văn Đức" → "Nguyen Van Duc". */
    static String plain(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").trim();
    }

    /**
     * Any confirmation text, on this thread, with BR-12's retries; the outcome is only ever logged.
     * Without the SMS gateway (development) the text goes to the log.
     */
    void send(String phone, String text) {
        SmsGateSender sender = gateway.getIfAvailable();
        if (sender == null) {
            log.info("Confirmation for {} (no SMS gateway configured, not sent): {}", PhoneNumbers.mask(phone), text);
            return;
        }
        String error = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                error = sender.deliver(phone, text);
            } catch (RuntimeException e) {
                error = e.getMessage();
            }
            if (error == null) {
                log.info("Confirmation sent by SMS to {}", PhoneNumbers.mask(phone));
                return;
            }
            if (attempt < ATTEMPTS) {
                try {
                    Thread.sleep(retryAfter.multipliedBy(attempt));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        log.error("Confirmation SMS to {} failed after {} attempts: {}; the app shows it",
                PhoneNumbers.mask(phone), ATTEMPTS, error);
    }
}
