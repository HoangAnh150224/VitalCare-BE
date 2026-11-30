package com.vn.vitalcare.module.system.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.billing.invoice.repo.InvoiceRepository;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.customer.Customer;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** UC-01 step 4: what the patient who pays at the desk is texted. */
class DeskPaymentSmsTest {

    private DeskPaymentSms sms() {
        return new DeskPaymentSms(mock(AppointmentRepository.class), mock(InvoiceRepository.class),
                mock(BookingConfirmationSms.class));
    }

    @Test
    @DisplayName("the text gives the day, the number, the code and the amount to bring")
    void text() {
        Customer patient = new Customer();
        patient.setFullName("Trần Thu Trang");
        Appointment visit = new Appointment();
        visit.setCustomer(patient);
        visit.setAppointmentDate(LocalDate.of(2026, 11, 11));
        visit.setQueueNumber(5);
        visit.setBookingCode("AB12CD34");

        assertEquals("VitalCare: Tran Thu Trang dang ky kham thanh cong cho Tran Thu Trang ngay 11/11/2026, "
                + "STT 5, ma AB12CD34. Vui long tra 150.000d tai quay le tan.",
                sms().text(visit, new BigDecimal("150000.0000")));
        assertEquals(true, sms().text(visit, null).contains("Vui long tra theo bang gia tai quay le tan."));
    }
}
