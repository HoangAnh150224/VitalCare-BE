package com.vn.vitalcare.module.care.customer.repo;

import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.care.encounter.ClinicalEncounter;
import com.vn.vitalcare.domain.care.customer.Customer;
import com.vn.vitalcare.domain.care.customer.CustomerStatus;
import com.vn.vitalcare.domain.iomt.device.DeviceAssignment;
import com.vn.vitalcare.domain.iomt.assignment.MonitoringAssignment;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.phone.PhoneNumbers;
import com.vn.vitalcare.shared.web.ListParams;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/**
 * Translates the parsed query string into a JPA {@link Specification}.
 *
 * <p>Unknown fields are ignored, as in {@code UserSpecifications}. Deleted
 * customers are always excluded — see {@link BaseEntitySpecifications}.
 */
public final class CustomerSpecifications {

    private CustomerSpecifications() {
    }

    public static Specification<Customer> from(ListParams params) {
        List<Specification<Customer>> specs = new ArrayList<>();
        specs.add(BaseEntitySpecifications.notDeleted());

        for (ListParams.Criterion criterion : params.filters()) {
            Specification<Customer> spec = switch (criterion.field()) {
                case "status" -> statusSpec(criterion);
                case "customerCode" -> customerCodeSpec(criterion);
                case "clinicId" -> clinicSpec(criterion);
                case "sameAccountAs" -> sameAccountSpec(criterion);
                default -> null;
            };
            if (spec != null) {
                specs.add(spec);
            }
        }

        // One term across the name, the number and the code -- the three
        // things a receptionist has in front of them when somebody walks in.
        params.search().ifPresent(term -> specs.add((root, query, cb) -> {
            // Left: a dependent has no account, and carries a name and number of their own.
            var user = root.join("user", JoinType.LEFT);
            return cb.or(
                    cb.like(cb.lower(user.get("fullName")), ListParams.likePattern(term)),
                    cb.like(user.get("phone"), ListParams.likePattern(PhoneNumbers.searchTail(term))),
                    cb.like(cb.lower(root.get("fullName")), ListParams.likePattern(term)),
                    cb.like(root.get("phone"), ListParams.likePattern(PhoneNumbers.searchTail(term))),
                    cb.like(cb.lower(root.get("customerCode")), ListParams.likePattern(term)),
                    cb.like(cb.lower(root.get("nationalId")), ListParams.likePattern(term)));
        }));

        List<Long> ids = params.ids();
        if (!ids.isEmpty()) {
            specs.add((root, query, cb) -> root.get("id").in(ids));
        }

        return Specification.allOf(specs);
    }

    /**
     * {@code sameAccountAs=<id>}: the profiles of that profile's account — its
     * owner's and the relatives' — for the desk giving a visit to the right one
     * of them (UC-02 B1). A value that is not an id matches nothing.
     */
    private static Specification<Customer> sameAccountSpec(ListParams.Criterion criterion) {
        Long id;
        try {
            id = Long.valueOf(criterion.value().trim());
        } catch (RuntimeException e) {
            return (root, query, cb) -> cb.disjunction();
        }
        return (root, query, cb) -> {
            Subquery<Long> owner = query.subquery(Long.class);
            Root<Customer> profile = owner.from(Customer.class);
            var guardianOfProfile = profile.join("guardian", JoinType.LEFT);
            owner.select(cb.coalesce(guardianOfProfile.<Long>get("id"), profile.<Long>get("id")))
                    .where(cb.equal(profile.get("id"), id));
            var guardian = root.join("guardian", JoinType.LEFT);
            return cb.or(cb.equal(root.get("id"), owner), cb.equal(guardian.get("id"), owner));
        };
    }

    /**
     * The customers a clinic serves: booked there at least once, seen there,
     * or followed by somebody who works there.
     */
    public static Specification<Customer> ofClinic(UUID clinicId) {
        return (root, query, cb) -> {
            Subquery<Long> booked = query.subquery(Long.class);
            Root<Appointment> appointment = booked.from(Appointment.class);
            booked.select(appointment.get("id")).where(
                    cb.equal(appointment.get("customer"), root),
                    cb.equal(appointment.get("clinic").get("clinicId"), clinicId),
                    cb.isNull(appointment.get("deletedAt")));

            Subquery<Long> followed = query.subquery(Long.class);
            Root<MonitoringAssignment> assignment = followed.from(MonitoringAssignment.class);
            followed.select(assignment.get("id")).where(
                    cb.equal(assignment.get("customer"), root),
                    cb.equal(assignment.get("employee").get("clinic").get("clinicId"), clinicId),
                    cb.isNull(assignment.get("unassignedAt")),
                    cb.isNull(assignment.get("deletedAt")));

            Subquery<Long> seen = query.subquery(Long.class);
            Root<ClinicalEncounter> encounter = seen.from(ClinicalEncounter.class);
            seen.select(encounter.get("id")).where(
                    cb.equal(encounter.get("customer"), root),
                    cb.equal(encounter.get("clinicId"), clinicId),
                    cb.isNull(encounter.get("deletedAt")));

            // Wearing (or having worn) one of its monitoring devices: their readings are the clinic's.
            Subquery<Long> monitored = query.subquery(Long.class);
            Root<DeviceAssignment> worn = monitored.from(DeviceAssignment.class);
            monitored.select(worn.get("id")).where(
                    cb.equal(worn.get("customer"), root),
                    cb.equal(worn.get("device").get("clinicId"), clinicId),
                    cb.isNull(worn.get("deletedAt")));

            return cb.or(cb.exists(booked), cb.exists(followed), cb.exists(seen), cb.exists(monitored));
        };
    }

    /**
     * What the front desk of one clinic may see: the customers it serves, and
     * everybody who has never booked anywhere — somebody who just registered
     * belongs to no clinic yet, and the desk has to find them to book for them.
     */
    public static Specification<Customer> visibleAtClinic(UUID clinicId) {
        Specification<Customer> unbooked = (root, query, cb) -> {
            Subquery<Long> any = query.subquery(Long.class);
            Root<Appointment> appointment = any.from(Appointment.class);
            any.select(appointment.get("id")).where(
                    cb.equal(appointment.get("customer"), root),
                    cb.isNull(appointment.get("deletedAt")));
            // Seen somewhere without booking -- a walk-in -- is that clinic's
            // too, not everybody's: their record now holds health data.
            Subquery<Long> anyVisit = query.subquery(Long.class);
            Root<ClinicalEncounter> encounter = anyVisit.from(ClinicalEncounter.class);
            anyVisit.select(encounter.get("id")).where(
                    cb.equal(encounter.get("customer"), root),
                    cb.isNull(encounter.get("deletedAt")));
            // Followed by somebody's care team, too: their monitoring notes are health data.
            Subquery<Long> followed = query.subquery(Long.class);
            Root<MonitoringAssignment> assignment = followed.from(MonitoringAssignment.class);
            followed.select(assignment.get("id")).where(
                    cb.equal(assignment.get("customer"), root),
                    cb.isNull(assignment.get("deletedAt")));
            // Handed a device somewhere: their vital signs are health data too.
            Subquery<Long> anyDevice = query.subquery(Long.class);
            Root<DeviceAssignment> worn = anyDevice.from(DeviceAssignment.class);
            anyDevice.select(worn.get("id")).where(
                    cb.equal(worn.get("customer"), root),
                    cb.isNull(worn.get("deletedAt")));
            return cb.and(cb.not(cb.exists(any)), cb.not(cb.exists(anyVisit)), cb.not(cb.exists(followed)),
                    cb.not(cb.exists(anyDevice)));
        };
        return ofClinic(clinicId).or(unbooked);
    }

    /**
     * The one customer a term names exactly: their whole phone number,
     * customer code or identity number. A clinic may use these exact
     * identifiers to find somebody who has previously visited another clinic;
     * name and partial searches remain within its own scope.
     */
    public static Specification<Customer> exactly(String term) {
        String code = term.trim();
        var phone = PhoneNumbers.normalize(term);
        return (root, query, cb) -> {
            var byCode = cb.equal(cb.lower(root.get("customerCode")), code.toLowerCase(Locale.ROOT));
            var user = root.join("user", JoinType.LEFT);
            var byNationalId = cb.equal(cb.lower(root.get("nationalId")), code.toLowerCase(Locale.ROOT));
            return phone
                    .map(normalized -> cb.or(byCode, byNationalId,
                            cb.equal(user.get("phone"), normalized),
                            // A relative has no account; the number is their own.
                            cb.equal(root.get("phone"), normalized)))
                    .orElse(cb.or(byCode, byNationalId));
        };
    }

    private static Specification<Customer> clinicSpec(ListParams.Criterion criterion) {
        try {
            return ofClinic(UUID.fromString(criterion.value().trim()));
        } catch (IllegalArgumentException e) {
            return (root, query, cb) -> cb.disjunction();
        }
    }

    private static Specification<Customer> statusSpec(ListParams.Criterion criterion) {
        CustomerStatus status;
        try {
            status = CustomerStatus.from(criterion.value());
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

    private static Specification<Customer> customerCodeSpec(ListParams.Criterion criterion) {
        String value = criterion.value();
        return switch (criterion.operator()) {
            case LIKE -> (root, query, cb) ->
                    cb.like(cb.lower(root.get("customerCode")), ListParams.likePattern(value));
            default -> (root, query, cb) -> cb.equal(cb.lower(root.get("customerCode")), value.toLowerCase());
        };
    }
}
