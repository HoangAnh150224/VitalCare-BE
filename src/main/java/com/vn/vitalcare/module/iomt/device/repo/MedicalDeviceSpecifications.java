package com.vn.vitalcare.module.iomt.device.repo;

import com.vn.vitalcare.domain.iomt.device.DeviceStatus;
import com.vn.vitalcare.domain.iomt.device.MedicalDevice;
import com.vn.vitalcare.shared.data.BaseEntitySpecifications;
import com.vn.vitalcare.shared.web.ListParams;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/** Translates the parsed query string into a JPA {@link Specification}; deleted rows are excluded. */
public final class MedicalDeviceSpecifications {

    private MedicalDeviceSpecifications() {
    }

    public static Specification<MedicalDevice> from(ListParams params) {
        List<Specification<MedicalDevice>> specs = new ArrayList<>();
        specs.add(BaseEntitySpecifications.notDeleted());

        for (ListParams.Criterion criterion : params.filters()) {
            if ("clinicId".equals(criterion.field())) {
                try {
                    specs.add(atClinic(UUID.fromString(criterion.value().trim())));
                } catch (IllegalArgumentException e) {
                    specs.add((root, query, cb) -> cb.disjunction());
                }
            }
            // FE-02 Device Status Monitoring: ONLINE / OFFLINE.
            if ("connectivity".equals(criterion.field())) {
                String value = criterion.value() == null ? "" : criterion.value().trim().toUpperCase();
                specs.add((root, query, cb) -> cb.equal(root.get("connectivity"), value));
            }
            if ("status".equals(criterion.field())) {
                try {
                    DeviceStatus status = DeviceStatus.from(criterion.value());
                    if (status != null) {
                        specs.add((root, query, cb) -> cb.equal(root.get("status"), status));
                    }
                } catch (IllegalArgumentException e) {
                    specs.add((root, query, cb) -> cb.disjunction());
                }
            }
        }

        params.search().ifPresent(term -> specs.add((root, query, cb) -> cb.or(
                cb.like(cb.lower(root.get("deviceCode")), ListParams.likePattern(term)),
                cb.like(cb.lower(root.get("serialNumber")), ListParams.likePattern(term)),
                cb.like(cb.lower(root.get("model")), ListParams.likePattern(term)))));

        List<Long> ids = params.ids();
        if (!ids.isEmpty()) {
            specs.add((root, query, cb) -> root.get("id").in(ids));
        }
        return Specification.allOf(specs);
    }

    /** Only one clinic's devices: the {@code clinicId} filter. */
    public static Specification<MedicalDevice> atClinic(UUID clinicId) {
        return (root, query, cb) -> cb.equal(root.get("clinic").get("clinicId"), clinicId);
    }
}
