package com.vn.vitalcare.module.clinic.examroom.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyShort;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vn.vitalcare.module.clinic.clinic.security.ClinicRowLevel;
import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.module.clinic.examroom.repo.ExamRoomRepository;
import com.vn.vitalcare.module.clinic.examroom.service.impl.ExamRoomServiceImpl;
import com.vn.vitalcare.module.clinic.schedule.repo.DoctorScheduleRepository;
import com.vn.vitalcare.module.clinic.schedule.repo.DoctorWorkingHoursRepository;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.clinic.schedule.DoctorWorkingHours;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.domain.clinic.examroom.ExamRoom;
import com.vn.vitalcare.domain.clinic.examroom.ExamRoomStatus;
import com.vn.vitalcare.shared.exception.ConflictException;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * What putting people in rooms guarantees: only a free room with a doctor on
 * duty takes anybody, it takes the doctor's next person, and every way of
 * leaving a room frees it for the next.
 */
class ExamRoomDispatchTest {

    private static final UUID CLINIC = UUID.fromString("5b1f8c2e-6a3d-4f7e-9c41-2d8e0a7b3c19");
    // Tuesday 20 October 2026, 09:00 in Hanoi.
    private static final Instant NOW = Instant.parse("2026-10-20T02:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 20);

    private ExamRoomRepository rooms;
    private AppointmentRepository appointments;
    private DoctorWorkingHoursRepository hours;
    private ApplicationEventPublisher events;
    private RoomDispatcher dispatcher;
    private ExamRoomService service;

    private ExamRoom room;
    private Employee doctor;
    private Employee caller;

    @BeforeEach
    void setUp() {
        rooms = mock(ExamRoomRepository.class);
        appointments = mock(AppointmentRepository.class);
        hours = mock(DoctorWorkingHoursRepository.class);
        events = mock(ApplicationEventPublisher.class);
        ClinicService clinicService = mock(ClinicService.class);
        when(clinicService.timeZone()).thenReturn(ZoneId.of("Asia/Ho_Chi_Minh"));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        // KAN-149: the caller is the front desk unless a test says otherwise.
        caller = new Employee();
        ReflectionTestUtils.setField(caller, "id", 12L);
        caller.setStaffType(com.vn.vitalcare.domain.clinic.staff.StaffType.RECEPTIONIST);
        com.vn.vitalcare.module.clinic.staff.service.EmployeeService employees =
                mock(com.vn.vitalcare.module.clinic.staff.service.EmployeeService.class);
        when(employees.getForCurrentUser()).thenReturn(caller);

        dispatcher = new RoomDispatcher(rooms, appointments, hours, mock(DoctorScheduleRepository.class),
                clinicService, events, mock(EntityManager.class), Duration.ofMinutes(3), clock);
        service = new ExamRoomServiceImpl(rooms, appointments, dispatcher, clinicService, () -> Optional.of(CLINIC),
                new ClinicRowLevel(() -> CLINIC), events, clock, mock(com.vn.vitalcare.module.care.appointment.service.VisitReturns.class),
                employees);

        Clinic clinic = new Clinic();
        ReflectionTestUtils.setField(clinic, "clinicId", CLINIC);
        room = new ExamRoom();
        ReflectionTestUtils.setField(room, "id", 7L);
        room.setClinic(clinic);
        room.setCode("P101");
        when(rooms.findForUpdate(7L)).thenReturn(Optional.of(room));
        when(rooms.findOne(any(Specification.class))).thenReturn(Optional.of(room));
        when(appointments.persist(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(rooms.persist(any())).thenAnswer(invocation -> invocation.getArgument(0));

        doctor = new Employee();
        ReflectionTestUtils.setField(doctor, "id", 11L);
    }

    @Test
    @DisplayName("a free room with a doctor on duty takes the doctor's next person")
    void dispatchFillsAFreeRoom() {
        onDuty();
        Appointment next = checkedIn(101L, 3);
        when(appointments.lockNextInQueue(eq(11L), any(), any(), eq(TODAY), any())).thenReturn(Optional.of(next));

        Optional<Appointment> called = dispatcher.dispatch(7L);

        assertSame(next, called.orElseThrow());
        assertEquals(AppointmentStatus.IN_EXAM, next.getStatus());
        assertSame(room, next.getExamRoom());
        assertNotNull(next.getCalledAt());
        assertEquals(ExamRoomStatus.OCCUPIED, room.getStatus());
        assertSame(next, room.getCurrentAppointment());
        verify(events).publishEvent(new ExamRoomEvents.BoardChanged(CLINIC));
    }

    @Test
    @DisplayName("BF-02: a visit from the clinic's shared line, with no doctor yet, gets the room's doctor when called in")
    void sharedVisitGetsTheRoomsDoctor() {
        onDuty();
        Appointment shared = checkedIn(102L, 4);
        shared.setEmployee(null);
        when(appointments.lockNextInQueue(eq(11L), eq(CLINIC), any(), eq(TODAY), any())).thenReturn(Optional.of(shared));

        dispatcher.dispatch(7L);

        assertSame(doctor, shared.getEmployee());
        assertEquals(AppointmentStatus.IN_EXAM, shared.getStatus());
        assertSame(shared, room.getCurrentAppointment());
    }

    @Test
    @DisplayName("BF-02: the room asks for its doctor's own visits and its clinic's shared line, today, sparing who was just passed over")
    void dispatchAsksForTheRoomsClinic() {
        onDuty();
        when(appointments.lockNextInQueue(anyLong(), any(), any(), any(), any())).thenReturn(Optional.empty());

        dispatcher.dispatch(7L);

        // 09:00 at the clinic, three minutes' grace for somebody passed over.
        verify(appointments).lockNextInQueue(11L, CLINIC, null, TODAY,
                java.time.OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC).minus(Duration.ofMinutes(3)));
    }

    @Test
    @DisplayName("KAN-145: pressing \"call next\" calls back somebody just passed over at once, with no grace")
    void callNextDoesNotWaitToRecall() {
        onDuty();
        Appointment passedOver = checkedIn(103L, 3);
        java.time.OffsetDateTime now = java.time.OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
        // Only an ask with no grace finds them: the room filling on its own would still wait.
        when(appointments.lockNextInQueue(11L, CLINIC, null, TODAY, now)).thenReturn(Optional.of(passedOver));

        service.callNext(7L);

        assertEquals(AppointmentStatus.IN_EXAM, passedOver.getStatus());
        assertSame(passedOver, room.getCurrentAppointment());
    }

    @Test
    @DisplayName("BF-02: joining the shared line (no doctor) tries every free room of the clinic; a doctor's visit, that doctor's room")
    void queueJoinedTriesTheClinicsFreeRooms() {
        RoomDispatcher mockDispatcher = mock(RoomDispatcher.class);
        AutoDispatch auto = new AutoDispatch(mockDispatcher, rooms, Runnable::run);
        when(rooms.findAvailableIdsAt(CLINIC)).thenReturn(List.of(7L, 8L));
        // One room failing does not stop the others.
        when(mockDispatcher.dispatch(7L)).thenThrow(new IllegalStateException("lock timeout"));

        auto.onQueueJoined(new ExamRoomEvents.QueueJoined(CLINIC, null));

        verify(mockDispatcher).dispatch(7L);
        verify(mockDispatcher).dispatch(8L);
        verify(mockDispatcher, never()).roomOfDoctor(any(), any());

        when(mockDispatcher.now()).thenReturn(java.time.LocalDateTime.of(TODAY, LocalTime.of(9, 0)));
        when(mockDispatcher.roomOfDoctor(eq(11L), any())).thenReturn(Optional.of(room));
        org.mockito.Mockito.clearInvocations(rooms, mockDispatcher);
        auto.onQueueJoined(new ExamRoomEvents.QueueJoined(CLINIC, 11L));
        verify(mockDispatcher).dispatch(7L);
        verify(rooms, never()).findAvailableIdsAt(any());
    }

    @Test
    @DisplayName("an occupied or paused room takes nobody, and the queue is not even read")
    void dispatchLeavesABusyRoomAlone() {
        onDuty();
        room.occupy(checkedIn(100L, 1));
        assertTrue(dispatcher.dispatch(7L).isEmpty());

        room.release();
        room.pause();
        assertTrue(dispatcher.dispatch(7L).isEmpty());

        verify(appointments, never()).lockNextInQueue(anyLong(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a room with no doctor this session, or a doctor with nobody waiting, stays free")
    void dispatchNeedsADoctorAndSomebodyWaiting() {
        when(hours.findInRoomAt(eq(7L), anyShort(), any())).thenReturn(List.of());
        assertTrue(dispatcher.dispatch(7L).isEmpty());

        onDuty();
        when(appointments.lockNextInQueue(eq(11L), any(), any(), eq(TODAY), any())).thenReturn(Optional.empty());
        assertTrue(dispatcher.dispatch(7L).isEmpty());
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
    }

    @Test
    @DisplayName("finishing completes the visit and frees the room for the next")
    void finishFreesTheRoom() {
        Appointment inside = inRoom(100L);

        service.finish(7L, null);

        assertEquals(AppointmentStatus.COMPLETED, inside.getStatus());
        assertSame(room, inside.getExamRoom(), "the room stays on the visit as a record");
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
        assertNull(room.getCurrentAppointment());
        verify(events).publishEvent(new ExamRoomEvents.RoomFreed(CLINIC, 7L));
    }

    @Test
    @DisplayName("passing somebody over sends them back to the queue, marked, and frees the room")
    void passOverRequeues() {
        Appointment inside = inRoom(100L);

        service.passOver(7L, null);

        assertEquals(AppointmentStatus.READY_FOR_EXAMINATION, inside.getStatus());
        assertNull(inside.getExamRoom());
        assertNotNull(inside.getSkippedAt());
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
        verify(events).publishEvent(new ExamRoomEvents.RoomFreed(CLINIC, 7L));
    }

    @Test
    @DisplayName("an empty room cannot be finished or passed over")
    void emptyRoomHasNobodyToFinish() {
        assertThrows(ConflictException.class, () -> service.finish(7L, null));
        assertThrows(ConflictException.class, () -> service.passOver(7L, null));
    }

    @Test
    @DisplayName("an action meant for one visit is refused once somebody else is in the room")
    void staleBoardActsOnNobody() {
        Appointment inside = inRoom(100L);
        AppointmentStatus before = inside.getStatus();

        assertThrows(ConflictException.class, () -> service.noShow(7L, 99L));
        assertThrows(ConflictException.class, () -> service.finish(7L, 99L));
        assertEquals(before, inside.getStatus(), "the visit inside is left alone");

        service.finish(7L, 100L);
        assertEquals(AppointmentStatus.COMPLETED, inside.getStatus());
    }

    @Test
    @DisplayName("calling next on a paused or occupied room is refused, saying why")
    void callNextExplainsRefusals() {
        room.pause();
        assertThrows(ConflictException.class, () -> service.callNext(7L));
        room.resume();
        room.occupy(checkedIn(100L, 1));
        assertThrows(ConflictException.class, () -> service.callNext(7L));
    }

    @Test
    @DisplayName("reopening a paused room with somebody still inside leaves it occupied, not free")
    void resumeKeepsTheOccupant() {
        inRoom(100L);
        room.pause();

        service.resume(7L);

        assertEquals(ExamRoomStatus.OCCUPIED, room.getStatus());
        verify(events, never()).publishEvent(new ExamRoomEvents.RoomFreed(CLINIC, 7L));
    }

    @Test
    @DisplayName("ending a visit elsewhere frees its room only if it is still the one inside")
    void releaseForMatchesTheOccupant() {
        Appointment inside = inRoom(100L);
        Appointment earlier = checkedIn(99L, 1);
        earlier.callInto(room, null);

        service.releaseFor(earlier);
        assertSame(inside, room.getCurrentAppointment());

        service.releaseFor(inside);
        assertNull(room.getCurrentAppointment());
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
    }

    @Test
    @DisplayName("a patient called in who never came is a no-show, and the room is free again")
    void noShowFreesTheRoom() {
        Appointment inside = inRoom(100L);

        service.noShow(7L, null);

        assertEquals(AppointmentStatus.NO_SHOW, inside.getStatus());
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
        verify(events).publishEvent(new ExamRoomEvents.RoomFreed(CLINIC, 7L));
    }

    @Test
    @DisplayName("a visit left in a room from yesterday is closed by the sweep; today's is left alone")
    void staleVisitIsClosed() {
        Appointment today = inRoom(100L);
        assertTrue(!dispatcher.closeStale(7L));
        assertSame(today, room.getCurrentAppointment());

        today.setAppointmentDate(TODAY.minusDays(1));
        assertTrue(dispatcher.closeStale(7L));
        assertEquals(AppointmentStatus.COMPLETED, today.getStatus());
        assertNull(room.getCurrentAppointment());
        assertEquals(ExamRoomStatus.AVAILABLE, room.getStatus());
    }

    @Test
    @DisplayName("a visit waiting for a doctor with no room now joins the shared line; one whose doctor has a room stays")
    void strandedVisitJoinsTheSharedLine() {
        Appointment stranded = checkedIn(110L, 1);
        when(appointments.findNeverCalledWithDoctorOn(TODAY)).thenReturn(List.of(stranded));
        when(hours.findRoomOfDoctorAt(eq(11L), anyShort(), any())).thenReturn(List.of());

        assertEquals(1, dispatcher.releaseStranded());

        assertNull(stranded.getEmployee());
        verify(events).publishEvent(new ExamRoomEvents.QueueJoined(stranded.getClinicId(), null));

        Appointment kept = checkedIn(111L, 2);
        when(appointments.findNeverCalledWithDoctorOn(TODAY)).thenReturn(List.of(kept));
        DoctorWorkingHours session = new DoctorWorkingHours(doctor, DayOfWeek.TUESDAY, LocalTime.of(8, 0),
                LocalTime.of(12, 0), 30, room);
        when(hours.findRoomOfDoctorAt(eq(11L), anyShort(), any())).thenReturn(List.of(session));

        assertEquals(0, dispatcher.releaseStranded());
        assertSame(doctor, kept.getEmployee());
    }

    @Test
    @DisplayName("KAN-149: a doctor works only the room of their own session, or the one their own patient is in")
    void doctorCannotOperateAColleaguesRoom() {
        caller.setStaffType(com.vn.vitalcare.domain.clinic.staff.StaffType.DOCTOR);
        Appointment inside = inRoom(100L);
        AppointmentStatus before = inside.getStatus();

        // Room 7 holds doctor 11's patient and is not doctor 12's room: all six are refused.
        Class<org.springframework.security.access.AccessDeniedException> denied =
                org.springframework.security.access.AccessDeniedException.class;
        assertThrows(denied, () -> service.pause(7L));
        assertThrows(denied, () -> service.resume(7L));
        assertThrows(denied, () -> service.finish(7L, null));
        assertThrows(denied, () -> service.passOver(7L, null));
        assertThrows(denied, () -> service.noShow(7L, null));
        assertThrows(denied, () -> service.callNext(7L));
        assertEquals(before, inside.getStatus());
        assertEquals(ExamRoomStatus.OCCUPIED, room.getStatus());

        // Their session puts them in room 7: theirs to work.
        DoctorWorkingHours session = new DoctorWorkingHours(caller, DayOfWeek.TUESDAY, LocalTime.of(8, 0),
                LocalTime.of(12, 0), 30, room);
        when(hours.findRoomOfDoctorAt(eq(12L), anyShort(), any())).thenReturn(List.of(session));
        service.pause(7L);
        assertEquals(ExamRoomStatus.PAUSED, room.getStatus());
        service.resume(7L);

        // No session now, but the patient inside is their own: they may still finish.
        when(hours.findRoomOfDoctorAt(eq(12L), anyShort(), any())).thenReturn(List.of());
        inside.setEmployee(caller);
        service.finish(7L, null);
        assertEquals(AppointmentStatus.COMPLETED, inside.getStatus());
    }

    private void onDuty() {
        DoctorWorkingHours session = new DoctorWorkingHours(doctor, DayOfWeek.TUESDAY, LocalTime.of(8, 0),
                LocalTime.of(12, 0), 30, room);
        when(hours.findInRoomAt(eq(7L), anyShort(), any())).thenReturn(List.of(session));
    }

    private Appointment inRoom(Long id) {
        Appointment appointment = checkedIn(id, 1);
        appointment.callInto(room, null);
        room.occupy(appointment);
        return appointment;
    }

    private Appointment checkedIn(Long id, int queueNumber) {
        Appointment appointment = new Appointment();
        ReflectionTestUtils.setField(appointment, "id", id);
        appointment.setCustomer(new Customer());
        appointment.setEmployee(doctor);
        appointment.setAppointmentDate(TODAY);
        appointment.setQueueNumber(queueNumber);
        appointment.checkIn(null, null);
        return appointment;
    }
}
