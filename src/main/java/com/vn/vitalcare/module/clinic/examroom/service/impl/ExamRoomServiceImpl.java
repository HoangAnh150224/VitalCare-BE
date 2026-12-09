package com.vn.vitalcare.module.clinic.examroom.service.impl;

import com.vn.vitalcare.module.care.appointment.repo.AppointmentRepository;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.module.clinic.examroom.api.dto.ExamRoomRequest;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse.DoctorQueue;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse.DoctorRef;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse.RoomCard;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse.Visit;
import com.vn.vitalcare.module.clinic.examroom.repo.ExamRoomRepository;
import com.vn.vitalcare.module.clinic.examroom.repo.ExamRoomSpecifications;
import com.vn.vitalcare.module.care.appointment.service.VisitEvents;
import com.vn.vitalcare.module.care.appointment.service.VisitReturns;
import com.vn.vitalcare.module.clinic.examroom.api.dto.RoomBoardResponse.AwayVisit;
import com.vn.vitalcare.module.clinic.examroom.service.ExamRoomEvents;
import com.vn.vitalcare.module.clinic.examroom.service.ExamRoomService;
import com.vn.vitalcare.module.clinic.examroom.service.RoomDispatcher;
import com.vn.vitalcare.module.clinic.staff.service.ClinicScope;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.domain.clinic.examroom.ExamRoom;
import com.vn.vitalcare.domain.clinic.examroom.ExamRoomStatus;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import com.vn.vitalcare.shared.security.rowlevel.Action;
import com.vn.vitalcare.shared.web.ListParams;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The {@link ExamRoomService} the application runs on. */
@Service
@Transactional(readOnly = true)
public class ExamRoomServiceImpl implements ExamRoomService {

    private static final Set<String> SORTABLE = Set.of("id", "code", "name", "status");
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Order.asc("code"), Sort.Order.asc("id"));

    private final ExamRoomRepository rooms;
    private final AppointmentRepository appointments;
    private final RoomDispatcher dispatcher;
    private final ClinicService clinicService;
    private final ClinicScope clinicScope;
    private final RowLevelSecurity rowLevel;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final VisitReturns visitReturns;
    // KAN-149: who the caller is on staff, for checkOwnRoom.
    private final com.vn.vitalcare.module.clinic.staff.service.EmployeeService employees;

    public ExamRoomServiceImpl(ExamRoomRepository rooms,
                               AppointmentRepository appointments,
                               RoomDispatcher dispatcher,
                               ClinicService clinicService,
                               ClinicScope clinicScope,
                               RowLevelSecurity rowLevel,
                               ApplicationEventPublisher events,
                               Clock clock,
                               VisitReturns visitReturns,
                               com.vn.vitalcare.module.clinic.staff.service.EmployeeService employees) {
        this.employees = employees;
        this.rooms = rooms;
        this.appointments = appointments;
        this.dispatcher = dispatcher;
        this.clinicService = clinicService;
        this.clinicScope = clinicScope;
        this.rowLevel = rowLevel;
        this.events = events;
        this.clock = clock;
        this.visitReturns = visitReturns;
    }

    @Override
    public Page<ExamRoom> list(ListParams params) {
        return rooms.findAll(
                rowLevel.scope(ExamRoom.class, Action.READ).and(ExamRoomSpecifications.from(params)),
                params.pageable(SORTABLE, DEFAULT_SORT));
    }

    @Override
    public List<ExamRoom> getMany(List<Long> ids) {
        return rooms.findAll(Specification.allOf(
                rowLevel.byIds(ExamRoom.class, Action.READ, ids), BaseEntitySpecifications.notDeleted()));
    }

    @Override
    public ExamRoom get(Long id) {
        return find(id, Action.READ);
    }

    @Override
    @Transactional
    public ExamRoom create(ExamRoomRequest request) {
        Clinic clinic = clinicService.get(clinicFor(request.clinicId()));
        String code = request.code().trim();
        if (rooms.codeTaken(clinic.getClinicId(), code, null)) {
            throw new FieldValidationException("code", "Another room of this clinic already has that code");
        }

        ExamRoom room = new ExamRoom();
        room.setClinic(clinic);
        room.setCode(code);
        room.setName(blankToNull(request.name()));
        room.setDepartment(department(request.department(), null));

        ExamRoom saved = rooms.persist(room);
        // WITH CHECK against the complete row, after the flush; see DeviceServiceImpl.register.
        rooms.flush();
        rowLevel.checkWritable(saved);
        return saved;
    }

    @Override
    @Transactional
    public ExamRoom update(Long id, ExamRoomRequest request) {
        ExamRoom room = find(id, Action.WRITE);
        String code = request.code().trim();
        if (rooms.codeTaken(room.getClinicId(), code, room.getId())) {
            throw new FieldValidationException("code", "Another room of this clinic already has that code");
        }
        room.setCode(code);
        room.setName(blankToNull(request.name()));
        room.setDepartment(department(request.department(), room.getDepartment()));
        rowLevel.checkWritable(room);
        return rooms.persist(room);
    }

    @Override
    public RoomBoardResponse board(UUID clinicId) {
        UUID clinic = clinicFor(clinicId);
        LocalDateTime now = dispatcher.now();

        List<ExamRoom> clinicRooms = new ArrayList<>(rooms.findAll(Specification.allOf(
                rowLevel.scope(ExamRoom.class, Action.READ),
                BaseEntitySpecifications.notDeleted(),
                ExamRoomSpecifications.ofClinic(clinic))));
        // By department (in the order the specialties are listed, rooms outside any last), then by code.
        clinicRooms.sort(Comparator.comparingInt((ExamRoom room) -> departmentOrder(room.getDepartment()))
                .thenComparing(ExamRoom::getCode, String.CASE_INSENSITIVE_ORDER));

        // Everyone waiting, per doctor, in call order; a room takes its doctor's
        // queue, and whatever is left over waits with no room.
        Map<Long, List<Appointment>> queues = new LinkedHashMap<>();
        Map<Long, Employee> doctors = new LinkedHashMap<>();
        // BF-02 shared line: no doctor yet, whichever room comes free calls the first.
        List<Appointment> shared = new ArrayList<>();
        for (Appointment waiting : appointments.findWaitingAt(clinic, now.toLocalDate())) {
            if (waiting.getEmployee() == null) {
                shared.add(waiting);
                continue;
            }
            queues.computeIfAbsent(waiting.getEmployee().getId(), id -> new ArrayList<>()).add(waiting);
            doctors.putIfAbsent(waiting.getEmployee().getId(), waiting.getEmployee());
        }

        // Out of the room for services or another doctor, per doctor, with how far along they are.
        Map<Long, List<AwayVisit>> away = new LinkedHashMap<>();
        for (Appointment out : appointments.findAwayAt(clinic, now.toLocalDate())) {
            List<VisitReturns.Task> tasks = visitReturns.tasksOf(out);
            away.computeIfAbsent(out.getEmployee().getId(), id -> new ArrayList<>()).add(new AwayVisit(
                    Visit.of(out),
                    (int) tasks.stream().filter(VisitReturns.Task::done).count(),
                    tasks.size(),
                    tasks.stream().filter(task -> !task.done()).map(VisitReturns.Task::name).toList()));
            doctors.putIfAbsent(out.getEmployee().getId(), out.getEmployee());
        }

        List<RoomCard> cards = new ArrayList<>();
        // ponytail: one session lookup per room; a clinic has a handful. Batch it
        // into a single query if boards ever show dozens of rooms.
        for (ExamRoom room : clinicRooms) {
            Optional<Employee> doctor = dispatcher.doctorInRoom(room.getId(), now);
            List<Appointment> queue = doctor.map(d -> queues.remove(d.getId())).orElse(null);
            List<AwayVisit> out = doctor.map(d -> away.remove(d.getId())).orElse(null);
            Appointment current = room.getCurrentAppointment();
            cards.add(new RoomCard(
                    room.getId(),
                    room.getCode(),
                    room.getName(),
                    room.getDepartment(),
                    room.getStatus(),
                    doctor.map(DoctorRef::of).orElse(null),
                    current == null ? null : Visit.of(current),
                    queue == null ? List.of() : queue.stream().map(Visit::of).toList(),
                    out == null ? List.of() : out,
                    rowLevel.capabilities(room)));
        }

        // Doctors with nobody in a room for them: those waiting, and those away.
        java.util.Set<Long> left = new java.util.LinkedHashSet<>(queues.keySet());
        left.addAll(away.keySet());
        List<DoctorQueue> withoutRoom = left.stream()
                .map(id -> new DoctorQueue(
                        DoctorRef.of(doctors.get(id)),
                        queues.getOrDefault(id, List.of()).stream().map(Visit::of).toList(),
                        away.getOrDefault(id, List.of())))
                .toList();
        List<RoomBoardResponse.UnpaidVisit> unpaid = appointments.findUnpaidAt(clinic, now.toLocalDate()).stream()
                .map(visit -> new RoomBoardResponse.UnpaidVisit(Visit.of(visit), DoctorRef.of(visit.getEmployee())))
                .toList();
        return new RoomBoardResponse(clinic, OffsetDateTime.now(clock), cards, withoutRoom, unpaid,
                shared.stream().map(Visit::of).toList());
    }

    @Override
    @Transactional
    public RoomBoardResponse callNext(Long roomId) {
        ExamRoom room = lockForWrite(roomId);
        if (room.getStatus() == ExamRoomStatus.PAUSED) {
            throw new ConflictException("This room is paused; reopen it first");
        }
        if (room.getStatus() == ExamRoomStatus.OCCUPIED) {
            throw new ConflictException("Somebody is still in this room; finish or pass them over first");
        }
        if (dispatcher.doctorInRoom(roomId, dispatcher.now()).isEmpty()) {
            throw new ConflictException("No doctor is scheduled in this room right now");
        }
        // Pressed by somebody: no wait before calling back a patient just passed over (KAN-145).
        if (dispatcher.dispatchNow(roomId).isEmpty()) {
            throw new ConflictException("Nobody is waiting for this room's doctor");
        }
        return board(room.getClinicId());
    }

    @Override
    @Transactional
    public RoomBoardResponse passOver(Long roomId, Long expectedAppointmentId) {
        ExamRoom room = lockForWrite(roomId);
        Appointment current = requireOccupant(room, expectedAppointmentId);
        current.passOver(OffsetDateTime.now(clock));
        room.release();
        appointments.persist(current);
        rooms.persist(room);
        events.publishEvent(new ExamRoomEvents.RoomFreed(room.getClinicId(), room.getId()));
        return board(room.getClinicId());
    }

    @Override
    @Transactional
    public RoomBoardResponse noShow(Long roomId, Long expectedAppointmentId) {
        ExamRoom room = lockForWrite(roomId);
        Appointment current = requireOccupant(room, expectedAppointmentId);
        current.markNoShow();
        room.release();
        appointments.persist(current);
        rooms.persist(room);
        events.publishEvent(new ExamRoomEvents.RoomFreed(room.getClinicId(), room.getId()));
        events.publishEvent(new VisitEvents.VisitEnded(current.getId()));
        return board(room.getClinicId());
    }

    @Override
    @Transactional
    public RoomBoardResponse finish(Long roomId, Long expectedAppointmentId) {
        ExamRoom room = lockForWrite(roomId);
        Appointment current = requireOccupant(room, expectedAppointmentId);
        current.complete();
        room.release();
        appointments.persist(current);
        rooms.persist(room);
        events.publishEvent(new ExamRoomEvents.RoomFreed(room.getClinicId(), room.getId()));
        events.publishEvent(new VisitEvents.VisitEnded(current.getId()));
        return board(room.getClinicId());
    }

    @Override
    @Transactional
    public RoomBoardResponse pause(Long roomId) {
        ExamRoom room = lockForWrite(roomId);
        if (room.getStatus() == ExamRoomStatus.PAUSED) {
            throw new ConflictException("This room is already paused");
        }
        room.pause();
        rooms.persist(room);
        events.publishEvent(new ExamRoomEvents.BoardChanged(room.getClinicId()));
        return board(room.getClinicId());
    }

    @Override
    @Transactional
    public RoomBoardResponse resume(Long roomId) {
        ExamRoom room = lockForWrite(roomId);
        if (room.getStatus() != ExamRoomStatus.PAUSED) {
            throw new ConflictException("This room is not paused");
        }
        room.resume();
        rooms.persist(room);
        events.publishEvent(room.getStatus() == ExamRoomStatus.AVAILABLE
                ? new ExamRoomEvents.RoomFreed(room.getClinicId(), room.getId())
                : new ExamRoomEvents.BoardChanged(room.getClinicId()));
        return board(room.getClinicId());
    }

    @Override
    public boolean doctorSeeingNow(Long doctorId) {
        return dispatcher.seeingNow(doctorId);
    }

    @Override
    @Transactional
    public void releaseFor(Appointment appointment) {
        if (appointment.getExamRoom() == null) {
            return;
        }
        dispatcher.lock(appointment.getExamRoom().getId()).ifPresent(room -> {
            Appointment inside = room.getCurrentAppointment();
            if (inside != null && inside.getId().equals(appointment.getId())) {
                room.release();
                rooms.persist(room);
                events.publishEvent(new ExamRoomEvents.RoomFreed(room.getClinicId(), room.getId()));
            }
        });
    }

    /** The room through the write scope (another clinic's is not found), then locked and re-read. */
    private ExamRoom lockForWrite(Long roomId) {
        find(roomId, Action.WRITE);
        ExamRoom room = dispatcher.lock(roomId).orElseThrow(() -> new ResourceNotFoundException("Exam room", roomId));
        checkOwnRoom(room);
        return room;
    }

    /**
     * KAN-149: a doctor works the room their session puts them in now, or the
     * one their own patient is still in, never a colleague's. Whoever checks
     * patients in (the front desk, the clinic administrator) works every room
     * of the clinic, as does anybody who is not a doctor.
     */
    private void checkOwnRoom(ExamRoom room) {
        if (com.vn.vitalcare.shared.security.CurrentUser.has(
                com.vn.vitalcare.shared.security.Permissions.APPOINTMENTS_CHECK_IN)) {
            return;
        }
        Employee me;
        try {
            me = employees.getForCurrentUser();
        } catch (ConflictException noStaffProfile) {
            return;
        }
        if (me.getStaffType() != com.vn.vitalcare.domain.clinic.staff.StaffType.DOCTOR) {
            return;
        }
        Appointment inside = room.getCurrentAppointment();
        boolean myPatientInside = inside != null && inside.getEmployee() != null
                && me.getId().equals(inside.getEmployee().getId());
        boolean myRoomNow = dispatcher.roomOfDoctor(me.getId(), dispatcher.now())
                .filter(mine -> room.getId().equals(mine.getId()))
                .isPresent();
        if (!myPatientInside && !myRoomNow) {
            // Answered as the generic 403, which the FE already says in Vietnamese.
            throw new org.springframework.security.access.AccessDeniedException(
                    "A doctor may only operate the room of their own current session");
        }
    }

    private static Appointment requireOccupant(ExamRoom room, Long expectedAppointmentId) {
        Appointment current = room.getCurrentAppointment();
        if (current == null) {
            throw new ConflictException("Nobody is in this room");
        }
        if (expectedAppointmentId != null && !expectedAppointmentId.equals(current.getId())) {
            throw new ConflictException("Somebody else is in this room now");
        }
        return current;
    }

    /**
     * The clinic a request is about: the caller's own when they work at one
     * (another clinic answers as not found), the one named otherwise.
     */
    private UUID clinicFor(UUID requested) {
        Optional<UUID> own = clinicScope.currentClinicId();
        if (own.isPresent()) {
            if (requested != null && !requested.equals(own.get())) {
                throw new ResourceNotFoundException("Clinic", requested);
            }
            return own.get();
        }
        if (requested == null) {
            throw new FieldValidationException("clinicId", "Pick a clinic");
        }
        return clinicService.get(requested).getClinicId();
    }

    private ExamRoom find(Long id, Action action) {
        return rooms.findOne(Specification.allOf(
                        rowLevel.byId(ExamRoom.class, action, id), BaseEntitySpecifications.notDeleted()))
                .orElseThrow(() -> new ResourceNotFoundException("Exam room", id));
    }

    /** A department from the list of specialties (the one the room already has stays allowed), or none. */
    private static String department(String value, String current) {
        com.vn.vitalcare.module.clinic.staff.service.StaffProfileOptions.check("department", value, current,
                com.vn.vitalcare.module.clinic.staff.service.StaffProfileOptions.SPECIALTIES);
        return blankToNull(value);
    }

    /** Where a department sits on the board: Tim mạch, then Hô hấp, then anything else, then none. */
    private static int departmentOrder(String department) {
        if (department == null) {
            return 3;
        }
        return switch (department) {
            case "Tim mạch" -> 0;
            case "Hô hấp" -> 1;
            default -> 2;
        };
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
