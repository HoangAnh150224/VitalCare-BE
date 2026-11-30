package com.vn.vitalcare.module.care.appointment.repo;

import com.vn.vitalcare.module.care.appointment.service.BookingCodes;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import jakarta.persistence.criteria.JoinType;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.phone.PhoneNumbers;
import com.vn.vitalcare.shared.web.ListParams;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/**
 * Translates the parsed query string into a JPA {@link Specification}.
 *
 * <p>Unknown fields are ignored and unparseable values match nothing, as in
 * {@code UserSpecifications}. Deleted appointments are always excluded.
 */
public final class AppointmentSpecifications {

    private AppointmentSpecifications() {
    }

    public static Specification<Appointment> from(ListParams params) {
        List<Specification<Appointment>> specs = new ArrayList<>();
        specs.add(BaseEntitySpecifications.notDeleted());

        for (ListParams.Criterion criterion : params.filters()) {
            Specification<Appointment> spec = switch (criterion.field()) {
                case "status" -> statusSpec(criterion);
                case "appointmentDate" -> dateSpec(criterion);
                // Filtered through the nested id the response reports.
                case "customer.id", "customerId" -> customerSpec(criterion);
                case "clinic.id", "clinicId" -> clinicSpec(criterion);
                case "doctor.id", "employee.id", "employeeId" -> doctorSpec(criterion);
                default -> null;
            };
            if (spec != null) {
                specs.add(spec);
            }
        }

        params.search().ifPresent(term -> specs.add((root, query, cb) -> {
            var customer = root.join("customer");
            // Left: a dependent has no account, and carries a name and number of their own.
            var user = customer.join("user", JoinType.LEFT);
            // The slip's code as typed: any case, with or without its dash, and its
            // first characters are enough (JMFD finds JMFDJ728). Anything else is no code.
            String code = BookingCodes.normalize(term);
            return cb.or(
                    code.matches("[A-Z0-9]+")
                            ? cb.like(root.get("bookingCode"), code + "%")
                            : cb.disjunction(),
                    cb.like(cb.lower(user.get("fullName")), ListParams.likePattern(term)),
                    cb.like(user.get("phone"), ListParams.likePattern(PhoneNumbers.searchTail(term))),
                    cb.like(cb.lower(customer.get("fullName")), ListParams.likePattern(term)),
                    cb.like(customer.get("phone"), ListParams.likePattern(PhoneNumbers.searchTail(term))),
                    cb.like(cb.lower(customer.get("customerCode")), ListParams.likePattern(term)),
                    // UC-02: the desk finds a visit by the patient's citizen id too, exactly.
                    cb.equal(customer.get("nationalId"), term.trim()));
        }));

        List<Long> ids = params.ids();
        if (!ids.isEmpty()) {
            specs.add((root, query, cb) -> root.get("id").in(ids));
        }

        return Specification.allOf(specs);
    }

    /** The appointment a slip's code names; the code is already normalised. */
    public static Specification<Appointment> byBookingCode(String bookingCode) {
        return (root, query, cb) -> cb.equal(root.get("bookingCode"), bookingCode);
    }

    /**
     * Pins a query to one account's appointments — its owner's and those of
     * the relatives the owner registers for. The customer-facing endpoints.
     */
    public static Specification<Appointment> ofAccount(Long ownerCustomerId) {
        return (root, query, cb) -> {
            var customer = root.join("customer");
            return cb.or(
                    cb.equal(customer.get("id"), ownerCustomerId),
                    cb.equal(customer.join("guardian", JoinType.LEFT).get("id"), ownerCustomerId));
        };
    }

    /** One profile's appointments. */
    public static Specification<Appointment> ofCustomer(Long customerId) {
        return (root, query, cb) -> cb.equal(root.get("customer").get("id"), customerId);
    }

    private static Specification<Appointment> doctorSpec(ListParams.Criterion criterion) {
        try {
            Long employeeId = Long.valueOf(criterion.value().trim());
            return (root, query, cb) -> cb.equal(root.get("employee").get("id"), employeeId);
        } catch (NumberFormatException e) {
            return (root, query, cb) -> cb.disjunction();
        }
    }

    private static Specification<Appointment> statusSpec(ListParams.Criterion criterion) {
        AppointmentStatus status;
        try {
            status = AppointmentStatus.from(criterion.value());
        } catch (IllegalArgumentException e) {
            return (root, query, cb) -> cb.disjunction();
        }
        if (status == null) {
            return null;
        }
        return switch (criterion.operator()) {
            case NE -> (root, query, cb) -> cb.notEqual(root.get("status"), status);
            default -> (root, query, cb) -> cb.equal(root.get("status"), status);
        };
    }

    private static Specification<Appointment> dateSpec(ListParams.Criterion criterion) {
        LocalDate date;
        try {
            date = LocalDate.parse(criterion.value());
        } catch (DateTimeParseException e) {
            return (root, query, cb) -> cb.disjunction();
        }
        return switch (criterion.operator()) {
            case GTE -> (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("appointmentDate"), date);
            case LTE -> (root, query, cb) -> cb.lessThanOrEqualTo(root.get("appointmentDate"), date);
            case NE -> (root, query, cb) -> cb.notEqual(root.get("appointmentDate"), date);
            default -> (root, query, cb) -> cb.equal(root.get("appointmentDate"), date);
        };
    }

    private static Specification<Appointment> customerSpec(ListParams.Criterion criterion) {
        Long id;
        try {
            id = Long.valueOf(criterion.value().trim());
        } catch (NumberFormatException e) {
            return (root, query, cb) -> cb.disjunction();
        }
        return ofCustomer(id);
    }

    private static Specification<Appointment> clinicSpec(ListParams.Criterion criterion) {
        UUID id;
        try {
            id = UUID.fromString(criterion.value().trim());
        } catch (IllegalArgumentException e) {
            return (root, query, cb) -> cb.disjunction();
        }
        return (root, query, cb) -> cb.equal(root.get("clinic").get("clinicId"), id);
    }
}
