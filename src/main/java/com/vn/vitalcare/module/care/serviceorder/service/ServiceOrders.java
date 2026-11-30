package com.vn.vitalcare.module.care.serviceorder.service;

import com.vn.vitalcare.module.care.serviceorder.api.dto.ServiceOrderRequests;
import com.vn.vitalcare.module.care.serviceorder.repo.ServiceOrderFileRepository;
import com.vn.vitalcare.module.care.serviceorder.repo.ServiceOrderRepository;

import com.vn.vitalcare.module.care.appointment.service.VisitEvents;
import com.vn.vitalcare.module.billing.catalog.service.MedicalServiceCatalog;
import com.vn.vitalcare.module.billing.invoice.service.Invoices;
import com.vn.vitalcare.module.clinic.examroom.service.ExamRoomEvents;
import com.vn.vitalcare.module.care.encounter.repo.ClinicalEncounterRepository;
import com.vn.vitalcare.module.clinic.staff.service.EmployeeService;
import com.vn.vitalcare.domain.care.encounter.ClinicalEncounter;
import com.vn.vitalcare.domain.care.encounter.EncounterStatus;
import com.vn.vitalcare.domain.billing.catalog.MedicalService;
import com.vn.vitalcare.domain.care.serviceorder.ServiceOrder;
import com.vn.vitalcare.domain.care.serviceorder.ServiceOrderFile;
import com.vn.vitalcare.domain.care.serviceorder.ServiceOrderStatus;
import com.vn.vitalcare.domain.clinic.staff.StaffType;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.exception.ConflictException;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import com.vn.vitalcare.shared.security.CurrentUser;
import com.vn.vitalcare.shared.security.rowlevel.Action;
import com.vn.vitalcare.shared.storage.FileStorage;
import com.vn.vitalcare.shared.storage.UploadedFiles;
import com.vn.vitalcare.shared.web.ListParams;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Services ordered during an encounter and their results (Report 1 FE-22).
 *
 * <p>A doctor orders while the encounter is open; any clinical member of
 * staff of that clinic performs it and records the result, with files; the
 * doctor reviews it before concluding. Everything goes through the
 * {@code service_orders} clinic scope: another clinic's order is not found.
 *
 * <p>The encounter is read through its own repository and scope, not its
 * service, because the encounter service asks this one (through the
 * repository) whether it may conclude.
 */
@Service
@Transactional(readOnly = true)
public class ServiceOrders {

    static final long MAX_FILE_BYTES = 10L * 1024 * 1024;

    private static final Set<String> SORTABLE = Set.of("id", "createdAt", "status", "expectedResultAt");
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Order.asc("expectedResultAt"), Sort.Order.asc("id"));

    private final ServiceOrderRepository orders;
    private final ServiceOrderFileRepository files;
    private final ClinicalEncounterRepository encounters;
    private final MedicalServiceCatalog catalog;
    private final EmployeeService employeeService;
    private final UserService userService;
    private final FileStorage storage;
    private final RowLevelSecurity rowLevel;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final Invoices invoices;
    private final com.vn.vitalcare.module.system.notification.service.Notifier notifier;

    public ServiceOrders(ServiceOrderRepository orders,
                         ServiceOrderFileRepository files,
                         ClinicalEncounterRepository encounters,
                         MedicalServiceCatalog catalog,
                         EmployeeService employeeService,
                         UserService userService,
                         FileStorage storage,
                         RowLevelSecurity rowLevel,
                         Clock clock,
                         ApplicationEventPublisher events,
                         Invoices invoices,
                         com.vn.vitalcare.module.system.notification.service.Notifier notifier) {
        this.orders = orders;
        this.files = files;
        this.encounters = encounters;
        this.catalog = catalog;
        this.employeeService = employeeService;
        this.userService = userService;
        this.storage = storage;
        this.rowLevel = rowLevel;
        this.clock = clock;
        this.events = events;
        this.invoices = invoices;
        this.notifier = notifier;
    }

    public Page<ServiceOrder> list(ListParams params) {
        return orders.findAll(
                rowLevel.scope(ServiceOrder.class, Action.READ).and(ServiceOrderSpecifications.from(params)),
                params.pageable(SORTABLE, DEFAULT_SORT));
    }

    public ServiceOrder get(Long id) {
        return find(id, Action.READ);
    }

    /** An encounter's orders, for its page; the encounter itself through its read scope. */
    public List<ServiceOrder> forEncounter(Long encounterId) {
        encounter(encounterId, Action.READ);
        return orders.findByEncounter(encounterId);
    }

    @Transactional
    public ServiceOrder order(Long encounterId, ServiceOrderRequests.Order request) {
        requireDoctor("Only a doctor orders services");
        // Against the visit being concluded at the same moment; see ClinicalEncounterRepository.lockRow.
        encounters.lockRow(encounterId);
        ClinicalEncounter encounter = encounter(encounterId, Action.WRITE);
        if (encounter.getStatus() == EncounterStatus.COMPLETED) {
            throw new ConflictException("This encounter is concluded; services can no longer be ordered in it");
        }
        MedicalService service = catalog.orderable(request.serviceId());
        OffsetDateTime now = OffsetDateTime.now(clock);

        ServiceOrder order = new ServiceOrder();
        order.setEncounter(encounter);
        order.setCustomer(encounter.getCustomer());
        order.setClinic(encounter.getClinic());
        order.setService(service);
        order.setUnitPrice(service.getPrice());
        order.setInstruction(blankToNull(request.instruction()));
        order.setExpectedResultAt(now.plus(Duration.ofMinutes(service.getTurnaroundMinutes())));

        ServiceOrder saved = orders.persist(order);
        orders.flush();
        rowLevel.checkWritable(saved);
        // BF-03: billed on its own, and done once that bill is paid.
        invoices.issueForOrder(saved);
        return saved;
    }

    @Transactional
    public ServiceOrder start(Long id) {
        ServiceOrder order = find(id, Action.WRITE);
        if (order.getStatus() != ServiceOrderStatus.ORDERED) {
            throw new ConflictException("Only an order not yet started can be started");
        }
        requirePaidIfNotStarted(order);
        order.start(CurrentUser.id().orElse(null), OffsetDateTime.now(clock));
        ServiceOrder saved = orders.persist(order);
        events.publishEvent(new ExamRoomEvents.BoardChanged(saved.getClinicId()));
        return saved;
    }

    /** The result as text. Recording it again before the doctor has reviewed corrects it. */
    @Transactional
    public ServiceOrder recordResult(Long id, ServiceOrderRequests.Result request) {
        ServiceOrder order = find(id, Action.WRITE);
        if (order.getStatus() == ServiceOrderStatus.REVIEWED || order.getStatus() == ServiceOrderStatus.CANCELLED) {
            throw new ConflictException("This order is closed; its result can no longer change");
        }
        requirePaidIfNotStarted(order);
        order.setResultText(request.resultText().trim());
        boolean first = order.getStatus() != ServiceOrderStatus.RESULT_READY;
        if (first) {
            order.recordResult(CurrentUser.id().orElse(null), OffsetDateTime.now(clock));
        }
        ServiceOrder saved = orders.persist(order);
        if (first) {
            changed(saved);
            notifier.notify(com.vn.vitalcare.module.system.notification.service.VisitNotifications.accountOf(saved.getCustomer()),
                    com.vn.vitalcare.domain.system.notification.NotificationLevel.INFO, "result",
                    "Đã có kết quả " + saved.getService().getName(),
                    "Bác sĩ sẽ xem kết quả và tư vấn cho bạn.",
                    saved.getEncounter().getAppointment() == null ? null
                            : "/my-appointments/show/" + saved.getEncounter().getAppointment().getId());
            // KAN-154: the doctor who ordered it hears too, unless they entered the result themselves.
            Long doctor = saved.getCreatedById();
            if (doctor != null && !doctor.equals(CurrentUser.id().orElse(null))) {
                notifier.notify(doctor, com.vn.vitalcare.domain.system.notification.NotificationLevel.INFO, "result",
                        "Có kết quả dịch vụ bạn chỉ định: " + saved.getService().getName(),
                        "Bệnh nhân " + saved.getCustomer().getFullName() + ". Mời bác sĩ xem và duyệt kết quả.",
                        "/service-orders/show/" + saved.getId());
            }
        }
        return saved;
    }

    @Transactional
    public ServiceOrder attach(Long id, MultipartFile upload) {
        ServiceOrder order = find(id, Action.WRITE);
        if (order.getStatus() == ServiceOrderStatus.REVIEWED || order.getStatus() == ServiceOrderStatus.CANCELLED) {
            throw new ConflictException("This order is closed; files can no longer be added");
        }
        requirePaidIfNotStarted(order);
        byte[] bytes = readChecked(upload);
        String key = storage.store(new ByteArrayInputStream(bytes));
        String name = safeName(upload.getOriginalFilename());
        ServiceOrderFile file = new ServiceOrderFile(order, name, upload.getContentType(), bytes.length, key);
        order.getFiles().add(files.save(file));
        return order;
    }

    /**
     * The visit an order's result is returned on, for whoever works the order
     * (the service technician): only once the order has a result, and only
     * for a registered visit.
     */
    public com.vn.vitalcare.domain.care.appointment.Appointment visitToReturnResultsOf(Long id) {
        ServiceOrder order = find(id, Action.WRITE);
        // From the moment the technician takes it on: they know when the result will be in,
        // and the patient leaves with the time to come back to the doctor's room for it.
        if (order.getStatus() != ServiceOrderStatus.IN_PROGRESS && order.getStatus() != ServiceOrderStatus.RESULT_READY
                && order.getStatus() != ServiceOrderStatus.REVIEWED) {
            throw new ConflictException("Start the service before telling the patient when to come back for its result");
        }
        com.vn.vitalcare.domain.care.appointment.Appointment visit = order.getEncounter().getAppointment();
        if (visit == null) {
            throw new ConflictException("This order's visit was not registered; there is no visit to return to");
        }
        return visit;
    }

    /** A file of an order the caller may read, with its bytes. */
    public StoredFile file(Long id, Long fileId) {
        find(id, Action.READ);
        ServiceOrderFile file = files.findOfOrder(id, fileId)
                .orElseThrow(() -> new ResourceNotFoundException("File", fileId));
        return new StoredFile(file.getOriginalName(), file.getContentType(), file.getSizeBytes(),
                storage.load(file.getStorageKey()));
    }

    @Transactional
    public ServiceOrder review(Long id) {
        requireDoctor("Only a doctor reviews a result");
        ServiceOrder order = find(id, Action.WRITE);
        if (order.getStatus() != ServiceOrderStatus.RESULT_READY) {
            throw new ConflictException("Only a result that is in can be reviewed");
        }
        order.review(CurrentUser.id().orElse(null), OffsetDateTime.now(clock));
        return orders.persist(order);
    }

    @Transactional
    public ServiceOrder cancel(Long id, ServiceOrderRequests.Cancel request) {
        requireDoctor("Only a doctor cancels an order");
        ServiceOrder order = find(id, Action.WRITE);
        if (order.getStatus() != ServiceOrderStatus.ORDERED && order.getStatus() != ServiceOrderStatus.IN_PROGRESS) {
            throw new ConflictException("Only an order without a result can be cancelled");
        }
        if (order.getEncounter().getStatus() == EncounterStatus.COMPLETED) {
            throw new ConflictException("This encounter is concluded; its orders can no longer change");
        }
        order.cancel(OffsetDateTime.now(clock), request.reason().trim());
        ServiceOrder saved = orders.persist(order);
        invoices.cancelForOrder(saved);
        changed(saved);
        return saved;
    }

    /** The visit this order is for may be away waiting on it; and the boards and portals look again. */
    private void changed(ServiceOrder order) {
        var appointment = order.getEncounter().getAppointment();
        events.publishEvent(new VisitEvents.OrdersChanged(appointment == null ? null : appointment.getId()));
        events.publishEvent(new ExamRoomEvents.BoardChanged(order.getClinicId()));
    }

    /** Full names of everybody an order mentions, for responses; one query for any number of orders. */
    public Map<Long, String> namesFor(Collection<ServiceOrder> list) {
        List<Long> ids = list.stream()
                .flatMap(order -> Arrays.stream(new Long[] {
                        order.getCreatedById(), order.getPerformedById(), order.getReviewedById()}))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            userService.getMany(ids).forEach(user -> names.put(user.getId(), user.getFullName()));
        }
        return names;
    }

    /** BF-03: nothing is done on an order — started, a result, a file — before its bill is paid. */
    private void requirePaidIfNotStarted(ServiceOrder order) {
        if (order.getStatus() == ServiceOrderStatus.ORDERED && !invoices.orderPaid(order)) {
            throw new ConflictException("This service is not paid yet; it is done once the patient has paid for it");
        }
    }

    /** Whether the order's own bill is paid (BF-03): the screens hold "start" back until it is. */
    public boolean paid(ServiceOrder order) {
        return invoices.orderPaid(order);
    }

    public Map<String, Boolean> capabilities(ServiceOrder order) {
        return rowLevel.capabilities(order);
    }

    /** Bytes of a stored file, for a download. */
    public record StoredFile(String name, String contentType, long sizeBytes, Resource content) {
    }

    /** What a result may carry: lab sheets and images, nothing executable or opaque. */
    private byte[] readChecked(MultipartFile upload) {
        return UploadedFiles.readChecked(upload, UploadedFiles.PDF_PNG_JPEG, MAX_FILE_BYTES,
                "A file can be at most 10 MB", "Only PDF, PNG and JPEG files are accepted");
    }

    /** The uploaded name, kept only for the download's file name: no path, no control characters. */
    private static String safeName(String raw) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"]", "").trim();
        if (name.isEmpty()) {
            name = "ket-qua";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    private void requireDoctor(String message) {
        if (employeeService.getForCurrentUser().getStaffType() != StaffType.DOCTOR) {
            throw new AccessDeniedException(message);
        }
    }

    private ClinicalEncounter encounter(Long id, Action action) {
        return encounters.findOne(Specification.allOf(
                        rowLevel.byId(ClinicalEncounter.class, action, id), BaseEntitySpecifications.notDeleted()))
                .orElseThrow(() -> new ResourceNotFoundException("Encounter", id));
    }

    private ServiceOrder find(Long id, Action action) {
        return orders.findOne(Specification.allOf(
                        rowLevel.byId(ServiceOrder.class, action, id), BaseEntitySpecifications.notDeleted()))
                .orElseThrow(() -> new ResourceNotFoundException("Service order", id));
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
