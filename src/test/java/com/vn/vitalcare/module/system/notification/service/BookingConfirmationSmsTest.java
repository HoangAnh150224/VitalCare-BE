package com.vn.vitalcare.module.system.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.care.registration.service.SmsGateSender;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.customer.Customer;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** BR-12: what the booking confirmation says, and the retries before giving up. */
class BookingConfirmationSmsTest {

    private final SmsGateSender esms = mock(SmsGateSender.class);

    @SuppressWarnings("unchecked")
    private BookingConfirmationSms sms(SmsGateSender gateway) {
        ObjectProvider<SmsGateSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        return new BookingConfirmationSms(mock(AppointmentRepository.class), provider, Duration.ZERO);
    }

    @Test
    @DisplayName("the text names who booked and for whom, the day, the number, the code and whether the fee is paid; it goes to the account")
    void text() {
        Customer owner = new Customer();
        owner.setFullName("Nguyễn Văn Đức");
        owner.setPhone("+84912345678");
        Customer daughter = new Customer();
        daughter.setFullName("Nguyễn Thị Hà");
        daughter.setGuardian(owner);
        Appointment visit = new Appointment();
        visit.setCustomer(daughter);
        visit.setAppointmentDate(LocalDate.of(2026, 11, 9));
        visit.setQueueNumber(7);
        visit.setBookingCode("K7M29QXA");

        assertEquals("VitalCare: Nguyen Van Duc dang ky kham thanh cong cho Nguyen Thi Ha ngay 09/11/2026, "
                + "STT 7, ma K7M29QXA. Phi kham: chua thanh toan.", sms(esms).text(visit));
        assertEquals("+84912345678", BookingConfirmationSms.accountOf(visit).getPhone());
    }

    @Test
    @DisplayName("a refused send is tried three more times, then given up; one that goes through stops there")
    void retries() {
        when(esms.deliver(any(), any())).thenReturn("CodeResult=99");
        sms(esms).send("+84912345678", "x");
        verify(esms, times(BookingConfirmationSms.ATTEMPTS)).deliver(eq("+84912345678"), eq("x"));

        SmsGateSender second = esms;
        when(second.deliver(any(), any())).thenReturn("CodeResult=99", (String) null);
        sms(esms).send("+84912345679", "y");
        verify(esms, times(2)).deliver(eq("+84912345679"), eq("y"));
    }

    @Test
    @DisplayName("without an SMS gateway (development) nothing is sent: the text is logged")
    void noGatewayNoSend() {
        sms(null).send("+84912345678", "x");
        verify(esms, never()).deliver(any(), any());
    }

    @Test
    @DisplayName("a new account is told so on the number it verified, through the same sender")
    void registration() {
        BookingConfirmationSms sender = mock(BookingConfirmationSms.class);
        new RegistrationSms(sender).onRegistered(
                new com.vn.vitalcare.module.care.registration.service.AccountRegistered("+84912345678"));
        verify(sender, org.mockito.Mockito.timeout(2000)).send("+84912345678", RegistrationSms.TEXT);
        assertEquals(true, RegistrationSms.TEXT.length() <= 160 && RegistrationSms.TEXT.chars().allMatch(c -> c < 128));
    }
}
