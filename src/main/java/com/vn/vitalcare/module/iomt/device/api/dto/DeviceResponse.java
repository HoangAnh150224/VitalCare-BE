package com.vn.vitalcare.module.iomt.device.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vn.vitalcare.domain.iomt.device.DeviceAssignment;
import com.vn.vitalcare.domain.iomt.device.DeviceStatus;
import com.vn.vitalcare.domain.iomt.device.MedicalDevice;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * A device, and who is wearing it now if anybody — what the device list is
 * read for.
 */
public record DeviceResponse(
        Long id,
        String deviceCode,
        String serialNumber,
        String deviceType,
        String manufacturer,
        String model,
        DeviceStatus status,
        OffsetDateTime lastSeenAt,
        OffsetDateTime registeredAt,
        UUID clinicId,
        Wearer currentPatient,
        /** FE-02: what the device last said about itself. */
        String connectivity,
        Integer batteryLevel,
        String firmwareVersion,
        OffsetDateTime lastSyncAt,
        OffsetDateTime pairedAt,
        /** Whether an MQTT/REST secret has been issued; the secret itself is never sent back. */
        boolean hasToken,
        /**
         * What the caller may do to this row, from the row-level write and
         * delete policies — the framework's {@code _can}, read by the client's
         * access control to hide buttons that would end in a 404 or 422. Empty
         * when there is no scope to report against.
         */
        @JsonProperty("_can")
        Map<String, Boolean> can) {

    /** The patient wearing the device, and since when. */
    public record Wearer(Long customerId, String customerCode, String fullName, OffsetDateTime since) {
    }

    /** Without row flags — for a caller with no scope to report against. */
    public static DeviceResponse from(MedicalDevice device, DeviceAssignment open) {
        return from(device, open, null);
    }

    public static DeviceResponse from(MedicalDevice device, DeviceAssignment open, RowLevelSecurity rowLevel) {
        Wearer wearer = null;
        if (open != null) {
            var customer = open.getCustomer();
            wearer = new Wearer(
                    customer.getId(), customer.getCustomerCode(), customer.getFullName(), open.getAssignedAt());
        }
        return new DeviceResponse(
                device.getId(),
                device.getDeviceCode(),
                device.getSerialNumber(),
                device.getDeviceType(),
                device.getManufacturer(),
                device.getModel(),
                device.getStatus(),
                device.getLastSeenAt(),
                device.getRegisteredAt(),
                // The id only: it reads off the proxy without loading the clinic.
                device.getClinic() == null ? null : device.getClinic().getClinicId(),
                wearer,
                device.getConnectivity(),
                device.getBatteryLevel(),
                device.getFirmwareVersion(),
                device.getLastSyncAt(),
                device.getPairedAt(),
                device.getTokenHash() != null,
                rowLevel == null ? Map.of() : rowLevel.capabilities(device));
    }
}
