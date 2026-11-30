package com.vn.vitalcare.module.care.appointment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyShort;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.module.clinic.clinic.security.ClinicRowLevel;
import com.vn.vitalcare.module.care.appointment.api.dto.AppointmentUpdateRequest;
import com.vn.vitalcare.module.care.appointment.api.dto.BookingRequest;
import com.vn.vitalcare.module.care.appointment.api.dto.RescheduleRequest;
import com.vn.vitalcare.module.care.appointment.api.dto.StaffBookingRequest;
import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.care.appointment.service.impl.AppointmentServiceImpl;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicProperties;
import com.vn.vitalcare.module.clinic.clinic.repo.ClinicRepository;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.module.clinic.clinic.service.impl.ClinicServiceImpl;
import com.vn.vitalcare.module.care.customer.repo.CustomerRepository;
import com.vn.vitalcare.module.care.customer.service.impl.CustomerServiceImpl;
import com.vn.vitalcare.module.clinic.schedule.repo.DoctorScheduleRepository;
import com.vn.vitalcare.module.clinic.schedule.repo.DoctorWorkingHoursRepository;
import com.vn.vitalcare.module.clinic.schedule.service.impl.DoctorAvailabilityServiceImpl;
import com.vn.vitalcare.module.clinic.staff.service.ClinicScope;
import com.vn.vitalcare.module.clinic.staff.service.EmployeeService;
import com.vn.vitalcare.module.clinic.examroom.repo.ExamRoomRepository;
import com.vn.vitalcare.module.clinic.examroom.service.ExamRoomService;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.care.customer.CustomerStatus;
import com.vn.vitalcare.domain.clinic.schedule.DoctorSchedule;
import com.vn.vitalcare.domain.clinic.schedule.DoctorWorkingHours;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.domain.care.customer.PatientActivationSource;
import com.vn.vitalcare.domain.security.user.User;
import com.vn.vitalcare.domain.security.user.UserStatus;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import com.vn.vitalcare.shared.security.rowlevel.RowLevelViolationException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.ApplicationEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Registering a visit at a clinic for a day (BF-02, the clinic's shared
 * line), the queue number that gives, and what happens to the visit
 * afterwards.
 *
 * <p>Uses the real availability, clinic and customer services over mocked
 * repositories, so the size of the clinic's day, the number issued and the
 * activation a check-in causes are the production code paths. The clinic's
 * one doctor works Monday to Friday, 08:00–12:00 and 13:00–17:00, half an
 * hour a patient: sixteen turns a day.
 */
class AppointmentServiceTest {

    /** 10:00 on Monday 5 October in Ho Chi Minh City. */
    private static final Instant NOW = Instant.parse("2026-10-05T03:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 5);
    private static final LocalDate TUESDAY = TODAY.plusDays(1);
    private static final UUID CLINIC = UUID.fromString("5b1f8c2e-6a3d-4f7e-9c41-2d8e0a7b3c19");
    private static final UUID OTHER_CLINIC = UUID.fromString("c2a7e4d1-3b8f-4c62-9a15-7e0d3f9b2a48");
    private static final long DOCTOR = 11L;

    private AppointmentRepository repository;
    private AppointmentService service;
    private Customer customer;
    private CustomerRepository customers;
    private Employee doctor;
    private Clinic clinic;
    /** The signed-in receptionist's clinic; null for somebody tied to none. */
    private UUID scopedTo;
    private ClinicRowLevel rowLevel;
    private ApplicationEventPublisher events;
    /** What the doctor has blocked on whichever day is asked about. */
    private final List<DoctorSchedule> blocked = new ArrayList<>();
    /** The clinic's day so far: visits it holds (not cancelled or missed), and the highest number issued. */
    private long held;
    private int issued;
    private EmployeeService employees;
    private DoctorWorkingHoursRepository hours;

    @BeforeEach
    void setUp() {
        setUp(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @SuppressWarnings("unchecked")
    private void setUp(Clock clock) {
        repository = mock(AppointmentRepository.class);
        when(repository.persist(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(repository.countActiveAtClinic(eq(CLINIC), any(), any())).thenAnswer(invocation -> held);
        when(repository.maxQueueNumberAtClinic(eq(CLINIC), any())).thenAnswer(invocation -> issued);

        clinic = new Clinic();
        clinic.setClinicId(CLINIC);
        clinic.setClinicName("VitalCare Clinic");
        ClinicRepository clinics = mock(ClinicRepository.class);
        when(clinics.findByClinicIdAndDeletedAtIsNull(CLINIC)).thenReturn(Optional.of(clinic));
        ClinicService clinicService = new ClinicServiceImpl(
                clinics, new ClinicProperties(ZoneId.of("Asia/Ho_Chi_Minh"), 30), clock, event -> { });

        doctor = mock(Employee.class);
        when(doctor.getId()).thenReturn(DOCTOR);
        when(doctor.getClinicId()).thenReturn(CLINIC);
        employees = mock(EmployeeService.class);
        when(employees.lockDoctor(DOCTOR)).thenReturn(doctor);
        when(employees.lockDoctor(99L)).thenThrow(new ResourceNotFoundException("Doctor", 99L));
        when(employees.doctorsOf(CLINIC)).thenReturn(List.of(doctor));

        hours = mock(DoctorWorkingHoursRepository.class);
        when(hours.findDay(eq(DOCTOR), anyShort())).thenAnswer(invocation -> {
            DayOfWeek day = DayOfWeek.of((short) invocation.getArgument(1));
            return day.getValue() > DayOfWeek.FRIDAY.getValue() ? List.of() : List.of(
                    new DoctorWorkingHours(doctor, day, LocalTime.of(8, 0), LocalTime.of(12, 0), 30),
                    new DoctorWorkingHours(doctor, day, LocalTime.of(13, 0), LocalTime.of(17, 0), 30));
        });
        DoctorScheduleRepository timeOff = mock(DoctorScheduleRepository.class);
        when(timeOff.findAll(any(Specification.class))).thenAnswer(invocation -> blocked);

        CustomerRepository customers = mock(CustomerRepository.class);
        when(customers.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        ClinicScope scope = () -> Optional.ofNullable(scopedTo);
        rowLevel = new ClinicRowLevel(() -> scopedTo);

        service = new AppointmentServiceImpl(
                repository,
                new CustomerServiceImpl(customers, scope, rowLevel, clock),
                clinicService,
                employees,
                new DoctorAvailabilityServiceImpl(hours, timeOff, repository, employees, clinicService, scope,
                        mock(ExamRoomRepository.class), clock),
                rowLevel,
                mock(ExamRoomService.class),
                events = mock(ApplicationEventPublisher.class),
                clock);

        customer = new Customer();
        customer.setUser(new User("+84912345678", null, "hash", "Nguyen Van A", UserStatus.ACTIVE));
        customer.setDateOfBirth(LocalDate.of(1990, 1, 1));
        customer.setGender("male");
        customer.setNationalId("001090000001");
        this.customers = customers;
        when(customers.findByIdAndDeletedAtIsNull(1L)).thenReturn(Optional.of(customer));
    }

    // --- registering ----------------------------------------------------------

    @Test
    @DisplayName("the first to register at a clinic for a day gets number 1, in the shared line: no doctor, no expected time")
    void firstRegistration() {
        Appointment booked = service.bookOwn(customer, booking(TUESDAY));

        assertEquals(1, booked.getQueueNumber());
        assertEquals(null, booked.getStartTime());
        assertEquals(null, booked.getEndTime());
        assertEquals(AppointmentStatus.BOOKED, booked.getStatus());
        assertEquals(null, booked.getEmployee());
        assertEquals(CLINIC, booked.getClinicId());
        assertEquals(TUESDAY, booked.getAppointmentDate());
        assertEquals("Check-up", booked.getReason());
        assertTrue(booked.getBookingCode().matches("[" + BookingCodes.ALPHABET + "]{8}"), booked.getBookingCode());
        assertEquals(CustomerStatus.NEUTRAL, customer.getStatus());
        verify(repository).lockClinicDay(CLINIC + "/" + TUESDAY);
    }

    @Test
    @DisplayName("the next number follows the last one the clinic issued that day; a cancelled number is not reused")
    void nextNumber() {
        // Six issued across the clinic's day and all still held: number 7.
        issued = 6;
        held = 6;
        Appointment seventh = service.bookOwn(customer, booking(TUESDAY));
        assertEquals(7, seventh.getQueueNumber());
        assertEquals(null, seventh.getStartTime());

        // One of the six cancelled: its place in the day is free again, its number is not.
        held = 5;
        assertEquals(7, service.bookOwn(customer, booking(TUESDAY)).getQueueNumber());
        // Numbered per clinic, never per doctor.
        verify(repository, never()).maxQueueNumber(any(), any());
    }

    @Test
    @DisplayName("today's capacity is every turn of the day, counted against every visit the day holds")
    void todayCountsEveryTurnOfTheDay() {
        // 10:00 now, four turns already started; turns() still gives the whole day of sixteen,
        // and the visits counted include the ones already seen.
        held = 15;
        Appointment booked = service.bookOwn(customer, booking(TODAY));
        assertEquals(TODAY, booked.getAppointmentDate());
        assertEquals(null, booked.getStartTime());

        held = 16;
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(TODAY)));
    }

    @Test
    @DisplayName("a day whose visits fill every doctor's turns together is refused, and nothing is saved")
    void fullDayIsRefused() {
        // A second doctor working mornings only: 16 + 8 turns at the clinic.
        Employee morningDoctor = otherDoctor();
        when(hours.findDay(eq(12L), anyShort())).thenAnswer(invocation -> List.of(new DoctorWorkingHours(
                morningDoctor, DayOfWeek.of((short) invocation.getArgument(1)), LocalTime.of(8, 0),
                LocalTime.of(12, 0), 30)));
        when(employees.doctorsOf(CLINIC)).thenReturn(List.of(doctor, morningDoctor));

        held = 23;
        assertEquals(null, service.bookOwn(customer, booking(TUESDAY)).getEmployee());

        held = 24;
        org.mockito.Mockito.clearInvocations(repository);
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(TUESDAY)));
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("blocked time takes its turns out of the clinic's day: fewer visits fit")
    void blockedTimeShrinksTheDay() {
        DoctorSchedule morning = new DoctorSchedule();
        morning.setStartTime(LocalTime.of(8, 0));
        morning.setEndTime(LocalTime.of(12, 0));
        blocked.add(morning);

        // Eight afternoon turns left.
        held = 7;
        assertEquals(TUESDAY, service.bookOwn(customer, booking(TUESDAY)).getAppointmentDate());

        held = 8;
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(TUESDAY)));
    }

    @Test
    @DisplayName("a day no doctor works, a past day and a day beyond the window are refused on the date")
    void unavailableDays() {
        LocalDate sunday = TODAY.plusDays(6);
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(sunday)));
        // Said apart: nobody works that day, or the day is full.
        assertEquals("No doctor sees patients at that clinic on that day",
                assertThrows(com.vn.vitalcare.shared.exception.FieldValidationException.class,
                        () -> service.bookOwn(customer, booking(sunday))).getMessage());
        held = 16;
        assertEquals("No doctor has a turn left at that clinic on that day",
                assertThrows(com.vn.vitalcare.shared.exception.FieldValidationException.class,
                        () -> service.bookOwn(customer, booking(TUESDAY))).getMessage());
        held = 0;
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(TODAY.minusDays(1))));
        assertField("appointmentDate", () -> service.bookOwn(customer, booking(TODAY.plusDays(31))));
    }

    @Test
    @DisplayName("a clinic that does not exist is refused on the clinic; a referral to somebody not a doctor, on the doctor")
    void unknownDoctor() {
        assertField("clinicId", () -> service.bookOwn(customer,
                new BookingRequest(null, null, OTHER_CLINIC, TUESDAY, "Check-up")));

        assertField("employeeId", () -> service.referFrom(inRoomWith(otherDoctor()), 99L, "x"));
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("the same patient cannot hold two registered visits at one clinic on one day")
    void duplicateIsRefused() {
        when(repository.existsScheduledAtClinic(any(), eq(CLINIC), eq(TUESDAY), eq(-1L))).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.bookOwn(customer, booking(TUESDAY)));
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("SRS 3.18: a clinic that has stopped operating takes no new visits")
    void inactiveClinicTakesNoVisits() {
        clinic.setOperatingStatus("INACTIVE");
        assertField("clinicId", () -> service.bookOwn(customer, booking(TUESDAY)));
        verify(repository, never()).persist(any());
    }

    // --- relatives --------------------------------------------------------------

    @Test
    @DisplayName("the account's owner registers a visit for a relative under the account: the visit is the relative's")
    void registersForARelative() {
        Customer child = relative();
        when(customers.findByIdAndGuardianIdAndDeletedAtIsNull(eq(5L), any())).thenReturn(Optional.of(child));

        Appointment booked = service.bookOwn(customer, new BookingRequest(5L, DOCTOR, CLINIC, TUESDAY, "Sốt"));

        assertEquals(child, booked.getCustomer());
        assertEquals("Nguyen Van Con", booked.getCustomer().getFullName());
        assertEquals(1, booked.getQueueNumber());
    }

    @Test
    @DisplayName("a profile of another account, and one with no date of birth yet, are refused on the patient")
    void relativeRules() {
        // 6 is nobody under this account.
        when(customers.findByIdAndGuardianIdAndDeletedAtIsNull(eq(6L), any())).thenReturn(Optional.empty());
        assertField("patientId", () -> service.bookOwn(customer, new BookingRequest(6L, DOCTOR, CLINIC, TUESDAY, "Sốt")));

        Customer incomplete = relative();
        incomplete.setDateOfBirth(null);
        when(customers.findByIdAndGuardianIdAndDeletedAtIsNull(eq(5L), any())).thenReturn(Optional.of(incomplete));
        assertField("patientId", () -> service.bookOwn(customer, new BookingRequest(5L, DOCTOR, CLINIC, TUESDAY, "Sốt")));

        // KAN-69: a date of birth and a gender without the ID number is still not enough.
        Customer noId = relative();
        noId.setNationalId(" ");
        when(customers.findByIdAndGuardianIdAndDeletedAtIsNull(eq(7L), any())).thenReturn(Optional.of(noId));
        assertField("patientId", () -> service.bookOwn(customer, new BookingRequest(7L, DOCTOR, CLINIC, TUESDAY, "Sốt")));

        // The owner's own profile is held to the same rule.
        customer.setGender(null);
        assertField("patientId", () -> service.bookOwn(customer, booking(TUESDAY)));
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("UC-02 B1: the desk gives a booked visit to another profile of the same account, never another's")
    void changesExamineeWithinTheAccount() {
        ReflectionTestUtils.setField(customer, "id", 1L);
        Customer child = relative();
        ReflectionTestUtils.setField(child, "id", 5L);
        when(customers.findByIdAndDeletedAtIsNull(5L)).thenReturn(Optional.of(child));
        Customer stranger = new Customer();
        ReflectionTestUtils.setField(stranger, "id", 9L);
        stranger.setDateOfBirth(LocalDate.of(1980, 1, 1));
        stranger.setGender("female");
        stranger.setNationalId("001180000001");
        when(customers.findByIdAndDeletedAtIsNull(9L)).thenReturn(Optional.of(stranger));
        Appointment appointment = stored(appointmentOn(TUESDAY));

        service.changeExaminee(1L, 5L);
        assertEquals(child, appointment.getCustomer());

        assertField("customerId", () -> service.changeExaminee(1L, 9L));
        assertEquals(child, appointment.getCustomer());

        appointment.checkIn(7L, null);
        assertThrows(ConflictException.class, () -> service.changeExaminee(1L, 1L));
    }

    private Customer relative() {
        Customer child = new Customer();
        child.setGuardian(customer);
        child.setFullName("Nguyen Van Con");
        child.setPhone("0912345678");
        child.setRelationship("child");
        child.setDateOfBirth(LocalDate.of(2018, 5, 1));
        child.setGender("male");
        child.setNationalId("001218000001");
        return child;
    }

    // --- the desk -------------------------------------------------------------

    @Test
    @DisplayName("a receptionist registers a visit with a doctor of their own clinic, with a note")
    void deskRegistersAtOwnClinic() {
        scopedTo = CLINIC;
        Appointment booked = service.bookFor(new StaffBookingRequest(1L, DOCTOR, CLINIC, TUESDAY, "Check-up", " Gọi trước "));

        assertEquals(CLINIC, booked.getClinicId());
        assertEquals("Gọi trước", booked.getNote());
    }

    @Test
    @DisplayName("a receptionist cannot register with another clinic's doctor: the write policy refuses the saved row")
    void deskCannotRegisterAtAnotherClinic() {
        scopedTo = OTHER_CLINIC;
        RowLevelViolationException e = assertThrows(RowLevelViolationException.class,
                () -> service.bookFor(new StaffBookingRequest(1L, DOCTOR, CLINIC, TUESDAY, "Check-up", null)));
        assertEquals("clinicId", e.field());
        // Checked after the flush, as the framework does; the exception rolls
        // the insert back with the transaction.
        verify(repository).flush();
    }

    @Test
    @DisplayName("a customer registers their own visit without holding any row-level scope")
    void customerIgnoresStaffScope() {
        scopedTo = OTHER_CLINIC;
        assertEquals(CLINIC, service.bookOwn(customer, booking(TUESDAY)).getClinicId());
    }

    @Test
    @DisplayName("another clinic's appointment is not found for a receptionist, by id or by code, to read or to change")
    void otherClinicIsNotFound() {
        Appointment appointment = stored(appointmentOn(TODAY));

        scopedTo = CLINIC;
        assertEquals(appointment, service.get(1L));
        assertEquals(appointment, service.getByCode(" k7m2-9qxa "));

        scopedTo = OTHER_CLINIC;
        assertThrows(ResourceNotFoundException.class, () -> service.get(1L));
        assertThrows(ResourceNotFoundException.class, () -> service.getByCode("K7M29QXA"));
        assertThrows(ResourceNotFoundException.class, () -> service.checkIn(1L));
        assertThrows(ResourceNotFoundException.class, () -> service.cancel(1L, "reason"));
        assertThrows(ResourceNotFoundException.class, () -> service.complete(1L));
        assertEquals(AppointmentStatus.BOOKED, appointment.getStatus());
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("the desk corrects the reason and its note while the visit is still open")
    void updateReasonAndNote() {
        Appointment appointment = stored(appointmentOn(TUESDAY));

        service.update(1L, new AppointmentUpdateRequest(" Tái khám ", " "));
        assertEquals("Tái khám", appointment.getReason());
        assertEquals(null, appointment.getNote());

        appointment.cancel(null, null, null);
        assertThrows(ConflictException.class, () -> service.update(1L, new AppointmentUpdateRequest("x", null)));
    }

    // --- check-in, completion, no-show ----------------------------------------

    @Test
    @DisplayName("checking in a neutral customer makes them a patient, through the check-in")
    void checkInActivatesNeutralCustomer() {
        Appointment appointment = stored(appointmentOn(TODAY));

        Appointment checkedIn = service.checkIn(1L);

        assertEquals(AppointmentStatus.CHECKED_IN, checkedIn.getStatus());
        assertEquals(CustomerStatus.PATIENT, customer.getStatus());
        assertEquals(PatientActivationSource.CHECK_IN, customer.getPatientActivationSource());
        assertEquals(appointment.getCheckedInAt(), customer.getPatientActivatedAt());
    }

    @Test
    @DisplayName("checking in tells the patient's account (what comes next depends on the fee)")
    void checkInTellsThePatient() {
        stored(appointmentOn(TODAY));
        service.checkIn(1L);
        verify(events, times(1)).publishEvent(any(VisitEvents.CheckedIn.class));
    }

    @Test
    @DisplayName("BR-04: ready for examination once both checked in and paid, in either order")
    void readyOnceCheckedInAndPaid() {
        Appointment paidFirst = stored(appointmentOn(TODAY));
        paidFirst.markPaid(java.time.OffsetDateTime.now());
        assertEquals(AppointmentStatus.BOOKED, paidFirst.getStatus(), "paying online does not check anybody in");
        assertEquals(AppointmentStatus.READY_FOR_EXAMINATION, service.checkIn(1L).getStatus());

        Appointment arrivedFirst = stored(appointmentOn(TODAY));
        service.checkIn(1L);
        assertEquals(AppointmentStatus.CHECKED_IN, arrivedFirst.getStatus());
        arrivedFirst.markPaid(java.time.OffsetDateTime.now());
        assertEquals(AppointmentStatus.READY_FOR_EXAMINATION, arrivedFirst.getStatus());
    }

    @Test
    @DisplayName("checking in somebody already a patient leaves their activation record alone")
    void checkInKeepsExistingPatient() {
        customer.activateAsPatient(PatientActivationSource.MANUAL, 7L, null);
        stored(appointmentOn(TODAY));

        service.checkIn(1L);

        assertEquals(PatientActivationSource.MANUAL, customer.getPatientActivationSource());
        assertEquals(7L, customer.getPatientActivatedById());
    }

    @Test
    @DisplayName("an appointment is checked in on its own day only, as the clinic counts days, and not once cancelled")
    void checkInRules() {
        stored(appointmentOn(TUESDAY));
        assertThrows(ConflictException.class, () -> service.checkIn(1L));
        assertEquals(CustomerStatus.NEUTRAL, customer.getStatus());

        Appointment cancelled = stored(appointmentOn(TODAY));
        cancelled.cancel(null, null, null);
        assertThrows(ConflictException.class, () -> service.checkIn(1L));

        // 18:00 UTC on 4 October is 01:00 on 5 October in Ho Chi Minh City.
        setUp(Clock.fixed(Instant.parse("2026-10-04T18:00:00Z"), ZoneOffset.UTC));
        stored(appointmentOn(TODAY));
        assertEquals(AppointmentStatus.CHECKED_IN, service.checkIn(1L).getStatus());
    }

    @Test
    @DisplayName("a visit completes only after check-in, by the desk or by its encounter being completed")
    @SuppressWarnings("unchecked")
    void completes() {
        Appointment appointment = stored(appointmentOn(TODAY));
        assertThrows(ConflictException.class, () -> service.complete(1L));

        service.checkIn(1L);
        assertEquals(AppointmentStatus.COMPLETED, service.complete(1L).getStatus());
        assertThrows(ConflictException.class, () -> service.complete(1L));

        // The encounter's path: no scope, and silent unless the visit is checked in.
        Appointment second = appointmentOn(TODAY);
        when(repository.findOne(any(Specification.class))).thenReturn(Optional.of(second));
        service.completeForEncounter(2L);
        assertEquals(AppointmentStatus.BOOKED, second.getStatus());
        second.checkIn(null, null);
        service.completeForEncounter(2L);
        assertEquals(AppointmentStatus.COMPLETED, second.getStatus());
        assertEquals(AppointmentStatus.COMPLETED, appointment.getStatus());
    }

    @Test
    @DisplayName("a no-show is a registered visit whose day has come; not a future one, not one already checked in")
    void noShow() {
        stored(appointmentOn(TUESDAY));
        assertThrows(ConflictException.class, () -> service.markNoShow(1L));

        Appointment today = stored(appointmentOn(TODAY));
        assertEquals(AppointmentStatus.NO_SHOW, service.markNoShow(1L).getStatus());
        assertThrows(ConflictException.class, () -> service.markNoShow(1L));
        assertThrows(ConflictException.class, () -> service.checkIn(1L));
        assertEquals(AppointmentStatus.NO_SHOW, today.getStatus());
    }

    @Test
    @DisplayName("UC-01 step 4: paying at the desk is kept and texted once; online again clears it; not once paid, nor after three no-shows")
    void paysAtTheDesk() {
        Appointment visit = appointmentOn(TUESDAY);
        when(repository.findOwn(eq(1L), any())).thenReturn(Optional.of(visit));

        service.choosePaymentAtDesk(customer, 1L, true);
        java.time.OffsetDateTime chosen = visit.getDeskPaymentChosenAt();
        assertNotNull(chosen);
        service.choosePaymentAtDesk(customer, 1L, true);
        assertEquals(chosen, visit.getDeskPaymentChosenAt());
        verify(events, times(1)).publishEvent(any(VisitEvents.DeskPaymentChosen.class));

        service.choosePaymentAtDesk(customer, 1L, false);
        assertNull(visit.getDeskPaymentChosenAt());

        when(repository.countNoShowsOfAccount(any())).thenReturn(3L);
        assertThrows(ConflictException.class, () -> service.choosePaymentAtDesk(customer, 1L, true));
        service.choosePaymentAtDesk(customer, 1L, false);

        when(repository.countNoShowsOfAccount(any())).thenReturn(0L);
        visit.markPaid(java.time.OffsetDateTime.now());
        assertThrows(ConflictException.class, () -> service.choosePaymentAtDesk(customer, 1L, true));
    }

    // --- cancelling and rescheduling ------------------------------------------

    @Test
    @DisplayName("a registered appointment cancels with the desk's reason; a checked-in one does not")
    void cancels() {
        stored(appointmentOn(TODAY.plusDays(2)));
        Appointment cancelled = service.cancel(1L, " Bác sĩ nghỉ đột xuất ");
        assertEquals(AppointmentStatus.CANCELLED, cancelled.getStatus());
        assertEquals("Bác sĩ nghỉ đột xuất", cancelled.getCancelReason());

        stored(appointmentOn(TODAY));
        service.checkIn(1L);
        assertThrows(ConflictException.class, () -> service.cancel(1L, "reason"));
    }

    @Test
    @DisplayName("BR-26: an appointment expected in under two hours can no longer be cancelled or rescheduled")
    void lateChangeIsRefused() {
        // NOW is 10:00 at the clinic; 11:00 today is one hour away.
        Appointment soon = stored(appointmentOn(TODAY));
        soon.setStartTime(LocalTime.of(11, 0));

        assertThrows(ConflictException.class, () -> service.cancel(1L, "reason"));
        assertThrows(ConflictException.class, () -> service.reschedule(1L, new RescheduleRequest(null, TUESDAY)));
        assertEquals(AppointmentStatus.BOOKED, soon.getStatus());
        assertEquals(TODAY, soon.getAppointmentDate());
    }

    @Test
    @DisplayName("rescheduling to another day at the clinic gives that day's next number in the shared line and keeps the code; the same day is refused")
    void reschedules() {
        Appointment appointment = stored(appointmentOn(TODAY.plusDays(2)));
        assertField("appointmentDate", () -> service.reschedule(1L, new RescheduleRequest(null, TODAY.plusDays(2))));
        assertField("appointmentDate",
                () -> service.reschedule(1L, new RescheduleRequest(DOCTOR, TODAY.plusDays(2))));

        issued = 3;
        held = 3;
        Appointment moved = service.reschedule(1L, new RescheduleRequest(null, TODAY.plusDays(3)));

        assertEquals(TODAY.plusDays(3), moved.getAppointmentDate());
        assertEquals(CLINIC, moved.getClinicId());
        assertEquals(4, moved.getQueueNumber());
        assertEquals(null, moved.getEmployee(), "back in the shared line, whoever the doctor was");
        assertEquals(null, moved.getStartTime());
        assertEquals(null, moved.getEndTime());
        assertEquals("K7M29QXA", moved.getBookingCode());
        assertEquals(AppointmentStatus.BOOKED, appointment.getStatus());
        verify(repository).maxQueueNumberAtClinic(CLINIC, TODAY.plusDays(3));
    }

    @Test
    @DisplayName("a visit in the shared line (no expected time) changes all through its day, not once the day has passed")
    void sharedVisitChangesUntilItsDayPasses() {
        Appointment today = stored(appointmentOn(TODAY));
        today.setStartTime(null);
        today.setEndTime(null);
        assertEquals(TUESDAY, service.reschedule(1L, new RescheduleRequest(null, TUESDAY)).getAppointmentDate());

        Appointment yesterday = stored(appointmentOn(TODAY.minusDays(1)));
        yesterday.setStartTime(null);
        yesterday.setEndTime(null);
        assertThrows(ConflictException.class, () -> service.cancel(1L, "reason"));
        assertThrows(ConflictException.class, () -> service.reschedule(1L, new RescheduleRequest(null, TUESDAY)));
        assertEquals(AppointmentStatus.BOOKED, yesterday.getStatus());
    }

    @Test
    @DisplayName("queue: the people the doctor calls first, in the rooms' order, and nobody else's")
    void queueAhead() {
        Employee otherDoctor = mock(Employee.class);
        when(otherDoctor.getId()).thenReturn(12L);
        Appointment first = waiting(1L, doctor);
        Appointment second = waiting(2L, doctor);
        Appointment elsewhere = waiting(3L, otherDoctor);
        Appointment me = waiting(4L, doctor);
        // Already in the order findWaitingAt returns: the query sorts, this only counts.
        when(repository.findWaitingAt(CLINIC, TODAY)).thenReturn(List.of(first, second, elsewhere, me));

        assertEquals(2, service.queueAhead(me));
        assertEquals(0, service.queueAhead(first));
        assertEquals(0, service.queueAhead(elsewhere));
    }

    @Test
    @DisplayName("queue: a patient passed over waits behind everyone never called")
    void queueAheadAfterPassOver() {
        Appointment fresh = waiting(1L, doctor);
        Appointment passedOver = waiting(2L, doctor);
        passedOver.passOver(java.time.OffsetDateTime.now());
        // findWaitingAt sorts skippedAt nulls first, as the rooms call.
        when(repository.findWaitingAt(CLINIC, TODAY)).thenReturn(List.of(fresh, passedOver));

        assertEquals(1, service.queueAhead(passedOver));
    }

    @Test
    @DisplayName("queue: nothing to count unless the visit is checked in for today")
    void queueAheadOnlyWhileWaitingToday() {
        Appointment registered = appointmentOn(TODAY);
        org.springframework.test.util.ReflectionTestUtils.setField(registered, "id", 5L);
        assertEquals(null, service.queueAhead(registered));

        Appointment tomorrow = appointmentOn(TUESDAY);
        tomorrow.checkIn(null, null);
        assertEquals(null, service.queueAhead(tomorrow));
        verify(repository, never()).findWaitingAt(any(), any());
    }

    @Test
    @DisplayName("BF-02: checked in but the examination fee not paid is not in the line yet")
    void unpaidIsNotInLine() {
        Appointment arrived = appointmentOn(TODAY);
        org.springframework.test.util.ReflectionTestUtils.setField(arrived, "id", 6L);
        arrived.checkIn(null, null);
        assertEquals(null, service.queueAhead(arrived));
    }

    @Test
    @DisplayName("BF-02: paying at the desk after check-in puts the visit in its doctor's line at once")
    void payingJoinsTheLine() {
        Appointment arrived = appointmentOn(TODAY);
        org.springframework.test.util.ReflectionTestUtils.setField(arrived, "id", 6L);
        arrived.setEmployee(doctor);
        arrived.checkIn(null, null);
        when(repository.lockById(6L)).thenReturn(Optional.of(arrived));
        java.time.OffsetDateTime paid = java.time.OffsetDateTime.parse("2026-10-26T08:00:00+07:00");

        service.markExamPaid(6L, paid);
        service.markExamPaid(6L, paid.plusHours(1));

        assertEquals(paid, arrived.getPaidAt(), "the first payment counts");
        verify(events, org.mockito.Mockito.times(1)).publishEvent(any(com.vn.vitalcare.module.clinic.examroom.service.ExamRoomEvents.QueueJoined.class));
    }

    private Appointment waiting(long id, Employee with) {
        Appointment appointment = appointmentOn(TODAY);
        org.springframework.test.util.ReflectionTestUtils.setField(appointment, "id", id);
        appointment.setEmployee(with);
        appointment.checkIn(null, null);
        appointment.markPaid(java.time.OffsetDateTime.parse("2026-10-26T07:00:00+07:00"));
        return appointment;
    }

    // --- out of the room, and referrals --------------------------------------------

    /** Today's visit with another doctor of the clinic, in that doctor's room now. */
    private Appointment inRoomWith(Employee with) {
        Appointment appointment = appointmentOn(TODAY);
        org.springframework.test.util.ReflectionTestUtils.setField(appointment, "id", 50L);
        appointment.setEmployee(with);
        appointment.checkIn(null, null);
        appointment.callInto(null, null);
        return appointment;
    }

    private Employee otherDoctor() {
        Employee other = mock(Employee.class);
        when(other.getId()).thenReturn(12L);
        when(other.getClinicId()).thenReturn(CLINIC);
        return other;
    }

    @Test
    @DisplayName("out of the room for services: the visit waits away, and only a patient in the room can be sent")
    void sendAway() {
        Appointment inRoom = inRoomWith(doctor);

        Appointment away = service.sendAway(inRoom);

        assertEquals(AppointmentStatus.AWAITING_RESULTS, away.getStatus());
        assertEquals(null, away.getExamRoom());
        assertThrows(ConflictException.class, () -> service.sendAway(away), "already out");
    }

    @Test
    @DisplayName("a referral: a new visit with the other doctor, checked in and first in line, tied to this one, which leaves the room")
    void referral() {
        Appointment origin = inRoomWith(otherDoctor());

        Appointment referral = service.referFrom(origin, DOCTOR, "Khám tai mũi họng");

        assertEquals(AppointmentStatus.READY_FOR_EXAMINATION, referral.getStatus());
        assertEquals(doctor, referral.getEmployee());
        assertEquals(origin, referral.getReferredFrom());
        assertTrue(referral.getReturnedAt() != null, "first in that doctor's queue");
        assertEquals("Khám tai mũi họng", referral.getReason());
        assertEquals(AppointmentStatus.AWAITING_RESULTS, origin.getStatus(), "the origin leaves the room");
    }

    @Test
    @DisplayName("a second referral to a doctor the patient is already waiting for is refused")
    void duplicateReferral() {
        Appointment origin = inRoomWith(otherDoctor());
        Appointment first = service.referFrom(origin, DOCTOR, "Khám tai mũi họng");
        when(repository.findReferralsOf(50L)).thenReturn(List.of(first));

        assertThrows(ConflictException.class, () -> service.referFrom(origin, DOCTOR, "Lần nữa"));
    }

    @Test
    @DisplayName("a referral to the same doctor, or from a visit not under way, is refused")
    void referralRefused() {
        assertField("employeeId", () -> service.referFrom(inRoomWith(doctor), DOCTOR, "x"));
        Appointment registered = appointmentOn(TODAY);
        assertThrows(ConflictException.class, () -> service.referFrom(registered, DOCTOR, "x"));
    }

    @Test
    @DisplayName("a visit away can still be completed: the doctor concludes without calling it back")
    void completeWhileAway() {
        Appointment away = service.sendAway(inRoomWith(doctor));
        stored(away);
        scopedTo = CLINIC;

        assertEquals(AppointmentStatus.COMPLETED, service.complete(50L).getStatus());
    }

    private static void assertField(String field, org.junit.jupiter.api.function.Executable call) {
        FieldValidationException e = assertThrows(FieldValidationException.class, call);
        assertEquals(field, e.field());
    }

    /**
     * The one appointment the repository holds, found by id or by code through
     * the caller's scope -- which a mock cannot run, so it is answered with the
     * same rule in memory.
     */
    @SuppressWarnings("unchecked")
    private Appointment stored(Appointment appointment) {
        when(repository.findOne(any(Specification.class)))
                .thenAnswer(invocation -> Optional.of(appointment).filter(rowLevel::canRead));
        return appointment;
    }

    /** Number 13 with the doctor that day: the 14:00 turn. */
    private Appointment appointmentOn(LocalDate date) {
        Appointment appointment = new Appointment();
        appointment.setCustomer(customer);
        appointment.setEmployee(doctor);
        appointment.setClinic(clinic);
        appointment.setAppointmentDate(date);
        appointment.setQueueNumber(13);
        appointment.setStartTime(LocalTime.of(14, 0));
        appointment.setEndTime(LocalTime.of(14, 30));
        appointment.setBookingCode("K7M29QXA");
        appointment.setReason("Check-up");
        return appointment;
    }

    @Test
    @DisplayName("a customer picks a day, not a doctor: the clinic places the visit, once a day per clinic")
    void clinicPlacesTheVisit() {
        // A doctor named in the request is ignored: the room that calls the visit in decides.
        Appointment booked = service.bookOwn(customer, new BookingRequest(null, DOCTOR, CLINIC, TUESDAY, "Sốt"));
        assertEquals(null, booked.getEmployee());
        assertEquals(CLINIC, booked.getClinicId());
        assertEquals(1, booked.getQueueNumber());
        assertEquals(null, booked.getStartTime());

        when(repository.existsScheduledAtClinic(any(), eq(CLINIC), eq(TUESDAY), any())).thenReturn(true);
        assertThrows(ConflictException.class,
                () -> service.bookOwn(customer, new BookingRequest(null, null, CLINIC, TUESDAY, "Sốt")));
    }

    @Test
    @DisplayName("no doctor with a turn left that day: the customer is told to pick another day")
    void noDoctorLeft() {
        issued = 16;
        held = 16;
        assertField("appointmentDate", () -> service.bookOwn(customer, new BookingRequest(null, null, CLINIC, TUESDAY, "Sốt")));

        // A clinic with no doctor at all has no turn to give either.
        held = 0;
        when(employees.doctorsOf(CLINIC)).thenReturn(List.of());
        assertField("appointmentDate", () -> service.bookOwn(customer, new BookingRequest(null, null, CLINIC, TUESDAY, "Sốt")));
        verify(repository, never()).persist(any());
    }

    @Test
    @DisplayName("J-01: still booked after the day's last turn is a no-show; today's wait while a turn is left")
    void sweepsNoShows() {
        Appointment yesterday = appointmentOn(TODAY.minusDays(1));
        ReflectionTestUtils.setField(yesterday, "id", 1L);
        Appointment today = appointmentOn(TODAY);
        ReflectionTestUtils.setField(today, "id", 2L);
        when(repository.findBookedUpTo(TODAY)).thenReturn(List.of(1L, 2L));
        when(repository.lockById(1L)).thenReturn(Optional.of(yesterday));
        when(repository.lockById(2L)).thenReturn(Optional.of(today));

        assertEquals(1, service.markNoShowsDue());
        assertEquals(AppointmentStatus.NO_SHOW, yesterday.getStatus());
        assertEquals(AppointmentStatus.BOOKED, today.getStatus(), "10:00 on a working day: turns are left");

        // 18:00 in Ho Chi Minh City: the 17:00 turn was the last one.
        setUp(Clock.fixed(Instant.parse("2026-10-05T11:00:00Z"), ZoneOffset.UTC));
        Appointment late = appointmentOn(TODAY);
        ReflectionTestUtils.setField(late, "id", 3L);
        when(repository.findBookedUpTo(TODAY)).thenReturn(List.of(3L));
        when(repository.lockById(3L)).thenReturn(Optional.of(late));
        assertEquals(1, service.markNoShowsDue());
        assertEquals(AppointmentStatus.NO_SHOW, late.getStatus());

        // A day with no turns at all (the schedule changed): today's visits are left for tomorrow's sweep.
        when(employees.doctorsOf(CLINIC)).thenReturn(List.of());
        Appointment noTurns = appointmentOn(TODAY);
        ReflectionTestUtils.setField(noTurns, "id", 4L);
        when(repository.findBookedUpTo(TODAY)).thenReturn(List.of(4L));
        when(repository.lockById(4L)).thenReturn(Optional.of(noTurns));
        assertEquals(0, service.markNoShowsDue());
        assertEquals(AppointmentStatus.BOOKED, noTurns.getStatus());
    }

    @Test
    @DisplayName("J-01 leaves alone a visit checked in between the read and the lock")
    void sweepSkipsCheckedIn() {
        Appointment yesterday = appointmentOn(TODAY.minusDays(1));
        ReflectionTestUtils.setField(yesterday, "id", 1L);
        when(repository.findBookedUpTo(TODAY)).thenReturn(List.of(1L));
        Appointment meanwhile = appointmentOn(TODAY.minusDays(1));
        meanwhile.checkIn(7L, null);
        when(repository.lockById(1L)).thenReturn(Optional.of(meanwhile));

        assertEquals(0, service.markNoShowsDue());
        assertEquals(AppointmentStatus.CHECKED_IN, meanwhile.getStatus());
    }

    @Test
    @DisplayName("open days: the next days with a place left, the weekend (no turns) and full days skipped")
    void openDays() {
        // Friday 9 October, two days asked: Friday, then Monday.
        List<AppointmentService.OpenDay> open = service.openDays(CLINIC, LocalDate.of(2026, 10, 9), 2);
        assertEquals(List.of(new AppointmentService.OpenDay(LocalDate.of(2026, 10, 9), 16),
                new AppointmentService.OpenDay(LocalDate.of(2026, 10, 12), 16)), open);

        held = 16;
        assertTrue(service.openDays(CLINIC, TODAY, 3).isEmpty(), "every day full");
    }

    private static BookingRequest booking(LocalDate date) {
        return new BookingRequest(null, DOCTOR, CLINIC, date, "Check-up");
    }
}