package com.vn.vitalcare.module.iomt.vitals.api;

import com.vn.vitalcare.module.iomt.vitals.service.DeviceUpload;
import com.vn.vitalcare.module.iomt.vitals.service.MyDevices;
import com.vn.vitalcare.module.iomt.vitals.service.SyncResult;

import com.vn.vitalcare.domain.iomt.device.DeviceAssignment;
import com.vn.vitalcare.domain.iomt.device.MedicalDevice;
import com.vn.vitalcare.shared.security.Permissions;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code /api/my_devices} — the patient app's side of a monitoring device (FE-02, FE-03). */
@RestController
@RequestMapping("/api/my_devices")
public class MyDeviceController {

    private final MyDevices myDevices;
    private final com.vn.vitalcare.module.iomt.monitoring.service.MonitoringOrders orders;
    private final com.vn.vitalcare.module.iomt.alert.service.AlertEngine alertEngine;

    public MyDeviceController(MyDevices myDevices,
                              com.vn.vitalcare.module.iomt.monitoring.service.MonitoringOrders orders,
                              com.vn.vitalcare.module.iomt.alert.service.AlertEngine alertEngine) {
        this.orders = orders;
        this.alertEngine = alertEngine;
        this.myDevices = myDevices;
    }

    /** One alert rule the wearer's readings are held against: the value is BELOW or ABOVE the threshold. */
    public record Threshold(String metric, String operator, java.math.BigDecimal threshold) {
    }

    public record MyDevice(Long deviceId, String deviceCode, String deviceType, String model, Long customerId,
                           String customerName, OffsetDateTime assignedAt, OffsetDateTime expectedReturnAt,
                           String connectivity, Integer batteryLevel, String firmwareVersion,
                           OffsetDateTime lastSeenAt, OffsetDateTime lastSyncAt, OffsetDateTime pairedAt,
                           boolean pairedWithMe, int cycleMinutes, List<Threshold> thresholds) {

        static MyDevice of(DeviceAssignment worn, Long me, int cycleMinutes, List<Threshold> thresholds) {
            MedicalDevice d = worn.getDevice();
            return new MyDevice(d.getId(), d.getDeviceCode(), d.getDeviceType(), d.getModel(),
                    worn.getCustomer().getId(), worn.getCustomer().getFullName(), worn.getAssignedAt(),
                    worn.getExpectedReturnAt(), d.getConnectivity(), d.getBatteryLevel(), d.getFirmwareVersion(),
                    d.getLastSeenAt(), d.getLastSyncAt(), d.getPairedAt(),
                    me != null && me.equals(d.getPairedByUserId()), cycleMinutes, thresholds);
        }
    }

    /**
     * The device as its wearer's phone sees it, with the cycle of the wearer's monitoring and the rules
     * the wearer's readings are held against.
     */
    private MyDevice view(DeviceAssignment worn) {
        Long wearer = worn.getCustomer().getId();
        return MyDevice.of(worn, com.vn.vitalcare.shared.security.CurrentUser.id().orElse(null),
                orders.cycleOf(wearer),
                alertEngine.rulesFor(wearer, worn.getDevice().getClinicId()).stream()
                        .map(r -> new Threshold(r.getMetric(), r.getOperator(), r.getThreshold())).toList());
    }

    public record PairRequest(String deviceCode) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.MY_DEVICES_READ + "')")
    public List<MyDevice> list() {
        return myDevices.worn().stream().map(this::view).toList();
    }

    @GetMapping("/{code}")
    @PreAuthorize("hasAuthority('" + Permissions.MY_DEVICES_READ + "')")
    public MyDevice get(@PathVariable String code) {
        return view(myDevices.wornByCode(code));
    }

    @PostMapping("/pair")
    @PreAuthorize("hasAuthority('" + Permissions.MY_DEVICES_WRITE + "')")
    public MyDevice pair(@RequestBody PairRequest request) {
        return view(myDevices.pair(request.deviceCode()));
    }

    @DeleteMapping("/{code}/pair")
    @PreAuthorize("hasAuthority('" + Permissions.MY_DEVICES_WRITE + "')")
    public MyDevice unpair(@PathVariable String code) {
        return view(myDevices.unpair(code));
    }

    /** Readings collected by the phone from the device; see docs/mobile-api.md. */
    @PostMapping("/{code}/readings")
    @PreAuthorize("hasAuthority('" + Permissions.MY_DEVICES_WRITE + "')")
    public SyncResult upload(@PathVariable String code, @Valid @RequestBody DeviceUpload upload) {
        return myDevices.upload(code, upload);
    }
}
