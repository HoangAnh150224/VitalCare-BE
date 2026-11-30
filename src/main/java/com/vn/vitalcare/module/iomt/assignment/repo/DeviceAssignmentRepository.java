package com.vn.vitalcare.module.iomt.assignment.repo;

import com.vn.vitalcare.domain.iomt.device.DeviceAssignment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Device-on-patient rows. "Open" means the device has not come back
 * ({@code unassignedAt} null) — what the partial unique indexes in 016 hold to.
 */
public interface DeviceAssignmentRepository extends JpaRepository<DeviceAssignment, Long> {

    /** The devices a patient has worn, newest first. */
    @EntityGraph(attributePaths = "device")
    List<DeviceAssignment> findByCustomerIdAndDeletedAtIsNullOrderByAssignedAtDesc(Long customerId);

    @EntityGraph(attributePaths = "device")
    Optional<DeviceAssignment> findFirstByCustomerIdAndUnassignedAtIsNullAndDeletedAtIsNull(Long customerId);

    @EntityGraph(attributePaths = "device")
    Optional<DeviceAssignment> findByIdAndCustomerIdAndDeletedAtIsNull(Long id, Long customerId);

    /** Who wore a device, newest first — its history. */
    @EntityGraph(attributePaths = {"customer", "customer.user"})
    List<DeviceAssignment> findByDeviceIdAndDeletedAtIsNullOrderByAssignedAtDesc(Long deviceId);

    /** The open assignment of each device in a page of devices, in one query. */
    @EntityGraph(attributePaths = {"customer", "customer.user"})
    List<DeviceAssignment> findByDeviceIdInAndUnassignedAtIsNullAndDeletedAtIsNull(Collection<Long> deviceIds);

    /** The device each of a page of patients wears now, in one query. */
    @EntityGraph(attributePaths = "device")
    List<DeviceAssignment> findByCustomerIdInAndUnassignedAtIsNullAndDeletedAtIsNull(Collection<Long> customerIds);

    boolean existsByDeviceIdAndUnassignedAtIsNullAndDeletedAtIsNull(Long deviceId);

    /** Every device worn now, with its wearer — the vital-sign overview, narrowed to the caller's patients after. */
    @EntityGraph(attributePaths = {"device", "customer"})
    @org.springframework.data.jpa.repository.Query("select a from DeviceAssignment a where a.unassignedAt is null"
            + " and a.deletedAt is null and (:clinicId is null or a.device.clinicId = :clinicId)"
            + " order by a.assignedAt desc")
    List<DeviceAssignment> findOpenWithPatients(
            @org.springframework.data.repository.query.Param("clinicId") java.util.UUID clinicId,
            org.springframework.data.domain.Pageable page);

    /** The devices a set of profiles wears now, with who wears each — the patient app's device list. */
    @EntityGraph(attributePaths = {"device", "customer"})
    List<DeviceAssignment> findWornByCustomerIdInAndUnassignedAtIsNullAndDeletedAtIsNull(Collection<Long> customerIds);
}
