package com.vn.vitalcare.module.care.encounter.service.impl;

import com.vn.vitalcare.domain.care.serviceorder.ServiceOrderStatus;
import com.vn.vitalcare.module.care.encounter.api.dto.VisitState;
import com.vn.vitalcare.module.care.encounter.api.dto.ReferRequest;
import com.vn.vitalcare.module.care.appointment.service.VisitReturns;
import com.vn.vitalcare.module.care.appointment.service.AppointmentService;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;
import java.util.stream.Stream;
import java.util.Objects;
import com.vn.vitalcare.shared.security.Permissions;
import com.vn.vitalcare.shared.security.CurrentUser;
import com.vn.vitalcare.domain.care.encounter.VisitVitals;
import com.vn.vitalcare.module.care.serviceorder.repo.ServiceOrderRepository;
import com.vn.vitalcare.domain.care.serviceorder.ServiceOrder;
import com.vn.vitalcare.module.care.customer.service.CustomerService;
import com.vn.vitalcare.module.care.encounter.api.dto.EncounterRequest;
import com.vn.vitalcare.module.care.encounter.repo.ClinicalEncounterRepository;
import com.vn.vitalcare.module.care.encounter.repo.ClinicalEncounterSpecifications;
import com.vn.vitalcare.module.care.encounter.service.ClinicalEncounterService;
import com.vn.vitalcare.module.clinic.staff.service.EmployeeService;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import com.vn.vitalcare.domain.care.encounter.ClinicalEncounter;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.care.customer.CustomerStatus;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.domain.care.encounter.EncounterStatus;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import com.vn.vitalcare.shared.security.rowlevel.Action;
import com.vn.vitalcare.shared.web.ListParams;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The {@link ClinicalEncounterService} the application runs on. */
@Service
@Transactional(readOnly = true)
public class ClinicalEncounterServiceImpl implements ClinicalEncounterService {

    private static final Set<String> SORTABLE = Set.of("id", "startedAt", "endedAt", "status");

    private static final Sort DEFAULT_SORT = Sort.by(Sort.Order.desc("startedAt"), Sort.Order.desc("id"));

    private final ClinicalEncounterRepository repository;
    private final CustomerService customerService;
    private final EmployeeService employeeService;
    private final AppointmentService appointmentService;
    private final Invoices invoices;
    // Concluding a visit waits for the results it ordered, and bills it.
    private final ServiceOrderRepository serviceOrders;
    private final RowLevelSecurity rowLevel;
    private final Clock clock;
    private final VisitReturns visitReturns;

    public ClinicalEncounterServiceImpl(ClinicalEncounterRepository repository,
                                        CustomerService customerService,
                                        EmployeeService employeeService,
                                        AppointmentService appointmentService,
                                        ServiceOrderRepository serviceOrders,
                                        RowLevelSecurity rowLevel,
                                        Clock clock,
                                        VisitReturns visitReturns,
                                        Invoices invoices) {
        this.invoices = invoices;
        this.repository = repository;
        this.customerService = customerService;
        this.employeeService = employeeService;
        this.appointmentService = appointmentService;
        this.serviceOrders = serviceOrders;
        this.rowLevel = rowLevel;
        this.clock = clock;
        this.visitReturns = visitReturns;
    }

    @Override
    public Page<ClinicalEncounter> list(ListParams params) {
        return repository.findAll(
                rowLevel.scope(ClinicalEncounter.class, Action.READ).and(ClinicalEncounterSpecifications.from(params)),
                params.pageable(SORTABLE, DEFAULT_SORT));
    }

    @Override
    public List<ClinicalEncounter> getMany(List<Long> ids) {
        return repository.findAll(Specification.allOf(
                rowLevel.byIds(ClinicalEncounter.class, Action.READ, ids), BaseEntitySpecifications.notDeleted()));
    }

    @Override
    public ClinicalEncounter get(Long id) {
        return find(id, Action.READ);
    }

    @Override
    @Transactional
    public ClinicalEncounter create(EncounterRequest request) {
        if (request.customerId() == null) {
            throw new FieldValidationException("customerId", "A patient is required");
        }
        Employee clinician = employeeService.getForCurrentUser();
        if (clinician.getClinic() == null) {
            throw new ConflictException("Your staff record is not tied to a clinic");
        }
        // Through the clinic scope customers already have: another clinic's
        // patient answers as not found.
        Customer patient = customerService.get(request.customerId());
        if (patient.getStatus() != CustomerStatus.PATIENT) {
            throw new ConflictException("Only a patient can have an encounter; activate them first");
        }

        ClinicalEncounter encounter = new ClinicalEncounter();
        encounter.setCustomer(patient);
        encounter.setEmployee(clinician);
        encounter.setClinic(clinician.getClinic());
        encounter.setStartedAt(OffsetDateTime.now(clock));
        if (request.appointmentId() != null) {
            Appointment visit = appointmentOf(patient, clinician, request.appointmentId());
            // One encounter per visit: its result and its bill hang on it. Two tabs pressing
            // "Bắt đầu khám" at once queue on the visit's row; the second finds the first's.
            repository.lockAppointment(visit.getId());
            if (repository.visitHasEncounter(visit.getId())) {
                throw new ConflictException("This visit already has an encounter");
            }
            encounter.setAppointment(visit);
        }
        apply(encounter, request);

        ClinicalEncounter saved = repository.persist(encounter);
        // WITH CHECK against the complete row, after the flush; see DeviceServiceImpl.register.
        repository.flush();
        rowLevel.checkWritable(saved);
        return saved;
    }

    @Override
    @Transactional
    public ClinicalEncounter update(Long id, EncounterRequest request) {
        ClinicalEncounter encounter = find(id, Action.WRITE);
        // A completed row with no end time cannot say when its window closed: locked.
        if (encounter.getStatus() == EncounterStatus.COMPLETED
                && (encounter.getEndedAt() == null
                        || OffsetDateTime.now(clock).isAfter(encounter.getEndedAt().plus(EDIT_WINDOW)))) {
            // ponytail: locked for good. BR-27's signed addenda are a separate
            // append-only record; add them when somebody has to amend a locked visit.
            throw new ConflictException("This encounter was completed more than 24 hours ago and is locked");
        }
        apply(encounter, request);
        rowLevel.checkWritable(encounter);
        return repository.persist(encounter);
    }

    @Override
    @Transactional
    public ClinicalEncounter complete(Long id) {
        repository.lockRow(id);
        ClinicalEncounter encounter = find(id, Action.WRITE);
        if (encounter.getStatus() == EncounterStatus.COMPLETED) {
            throw new ConflictException("This encounter is already completed");
        }
        // Concluding is the doctor signing the visit off: there has to be something to sign —
        // a diagnosis, or the conclusion written once the results were back.
        if (encounter.getDiagnosis() == null && encounter.getFinalConclusion() == null) {
            throw new ConflictException("Write the diagnosis before concluding the visit");
        }
        // Report 1 FE-22: the doctor concludes having seen every result.
        long outstanding = serviceOrders.findByEncounter(id).stream().filter(ServiceOrder::isOutstanding).count();
        if (outstanding > 0) {
            throw new ConflictException(
                    "%d ordered service(s) still have no reviewed result; review or cancel them first".formatted(outstanding));
        }
        encounter.setStatus(EncounterStatus.COMPLETED);
        // A nurse may have opened the form; the visit is the concluding doctor's.
        encounter.setEmployee(employeeService.getForCurrentUser());
        encounter.setEndedAt(OffsetDateTime.now(clock));
        rowLevel.checkWritable(encounter);
        // The visit this encounter documents is over too.
        if (encounter.getAppointment() != null) {
            appointmentService.completeForEncounter(encounter.getAppointment().getId());
        }
        // A visit begun before bills came first is billed at its end, as it used to be.
        invoices.billLegacyVisit(encounter);
        ClinicalEncounter saved = repository.persist(encounter);
        return saved;
    }

    /** The patient's own appointment, at the clinician's clinic; anything else is not this visit's. */
    private Appointment appointmentOf(Customer patient, Employee clinician, Long appointmentId) {
        Appointment appointment;
        try {
            appointment = appointmentService.getOwn(patient, appointmentId);
        } catch (ResourceNotFoundException e) {
            throw new FieldValidationException("appointmentId", "That appointment is not this patient's");
        }
        // getOwn reaches a whole account; the visit has to be this very person's.
        if (!patient.getId().equals(appointment.getCustomer().getId())) {
            throw new FieldValidationException("appointmentId", "That appointment is not this patient's");
        }
        if (!clinician.getClinic().getClinicId().equals(appointment.getClinicId())) {
            throw new FieldValidationException("appointmentId", "That appointment is at another clinic");
        }
        // Waiting for the doctor or already called into the room: either way, here.
        if (appointment.getStatus() != AppointmentStatus.CHECKED_IN
                && appointment.getStatus() != AppointmentStatus.READY_FOR_EXAMINATION
                && appointment.getStatus() != AppointmentStatus.IN_EXAM) {
            throw new FieldValidationException("appointmentId", "The patient has not checked in for that appointment");
        }
        // BF-02: seen once the examination fee is paid, as the queue would have it.
        if (appointment.getPaidAt() == null) {
            throw new FieldValidationException("appointmentId", "The examination fee for that appointment is not paid yet");
        }
        return appointment;
    }

    private static void apply(ClinicalEncounter encounter, EncounterRequest request) {
        encounter.setChiefComplaint(request.chiefComplaint().trim());
        encounter.setExaminationFindings(blankToNull(request.examinationFindings()));
        encounter.setVitals(noneMeasured(request.vitals()) ? null : request.vitals());
        encounter.setClinicalNote(blankToNull(request.clinicalNote()));
        encounter.setFollowUp(blankToNull(request.followUp()));
        // The diagnosis is the doctor's. Anyone else's value is ignored rather
        // than refused: a nurse's form opened before the doctor wrote one still
        // carries the old value, and refusing it would throw away the vitals
        // and findings saved with it. Their screen shows the field read-only.
        if (CurrentUser.has(Permissions.CLINICAL_ENCOUNTERS_CONCLUDE)) {
            encounter.setDiagnosis(blankToNull(request.diagnosis()));
        }
    }

    private static boolean noneMeasured(VisitVitals vitals) {
        return vitals == null || Stream.of(vitals.temperature(), vitals.pulse(), vitals.respiratoryRate(),
                vitals.systolicBp(), vitals.diastolicBp(), vitals.spo2(), vitals.weightKg(), vitals.heightCm())
                .allMatch(Objects::isNull);
    }

    /** One row through the caller's scope for {@code action}; outside it is a 404. See DeviceServiceImpl. */
    @Override
    @Transactional(readOnly = true)
    public VisitState visit(Long id) {
        return stateOf(find(id, Action.READ));
    }

    @Override
    @Transactional
    public VisitState sendOut(Long id) {
        ClinicalEncounter encounter = openVisitEncounter(id);
        Appointment appointment = encounter.getAppointment();
        boolean waiting = serviceOrders.findByEncounter(id).stream()
                .anyMatch(order -> order.getStatus() == ServiceOrderStatus.ORDERED
                        || order.getStatus() == ServiceOrderStatus.IN_PROGRESS);
        if (!waiting) {
            throw new ConflictException("Nothing ordered is waiting to be done; order a service first");
        }
        appointmentService.sendAway(appointment);
        return stateOf(encounter);
    }

    @Override
    @Transactional
    public VisitState refer(Long id, ReferRequest request) {
        ClinicalEncounter encounter = openVisitEncounter(id);
        appointmentService.referFrom(encounter.getAppointment(), request.employeeId(), request.reason());
        return stateOf(encounter);
    }

    /** The encounter, writable and still open, of a visit that is under way. */
    private ClinicalEncounter openVisitEncounter(Long id) {
        ClinicalEncounter encounter = find(id, Action.WRITE);
        if (encounter.getStatus() == EncounterStatus.COMPLETED) {
            throw new ConflictException("This encounter is concluded");
        }
        if (encounter.getAppointment() == null) {
            throw new ConflictException("This encounter is not tied to a registered visit");
        }
        return encounter;
    }

    private VisitState stateOf(ClinicalEncounter encounter) {
        Appointment appointment = encounter.getAppointment();
        if (appointment == null) {
            return new VisitState(null, null, null, false, List.of());
        }
        return new VisitState(appointment.getId(), appointment.getStatus(),
                appointment.getEmployee() == null ? null : appointment.getEmployee().getId(),
                appointment.getReturnedAt() != null
                && appointment.getStatus() == AppointmentStatus.READY_FOR_EXAMINATION, visitReturns.tasksOf(appointment));
    }

    private ClinicalEncounter find(Long id, Action action) {
        return repository.findOne(Specification.allOf(
                        rowLevel.byId(ClinicalEncounter.class, action, id), BaseEntitySpecifications.notDeleted()))
                .orElseThrow(() -> new ResourceNotFoundException("Clinical encounter", id));
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
