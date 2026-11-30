package com.vn.vitalcare.module.iomt.assignment.api;

import com.vn.vitalcare.module.iomt.assignment.api.dto.AssignmentRequests;
import com.vn.vitalcare.module.iomt.assignment.api.dto.CareTeamMemberResponse;
import com.vn.vitalcare.module.iomt.assignment.api.dto.DeviceAssignmentResponse;
import com.vn.vitalcare.module.iomt.assignment.service.CareAssignmentService;
import com.vn.vitalcare.shared.security.Permissions;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/customers/{id}/care-team} and {@code /api/customers/{id}/devices}
 * — a patient's carers and the device they wear, current and past.
 *
 * <p>Reading follows the customer record ({@code customers:read}); changing
 * either is {@code customers:assign}. Ending is a POST to the assignment rather
 * than a DELETE, because nothing is removed.
 */
@RestController
@RequestMapping("/api/customers/{customerId}")
public class CustomerCareController {

    private final CareAssignmentService service;
    private final com.vn.vitalcare.module.security.audit.service.AuditTrail audit;

    public CustomerCareController(CareAssignmentService service, com.vn.vitalcare.module.security.audit.service.AuditTrail audit) {
        this.audit = audit;
        this.service = service;
    }

    @GetMapping("/care-team")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_READ + "')")
    public List<CareTeamMemberResponse> careTeam(@PathVariable Long customerId) {
        return service.careTeam(customerId).stream().map(CareTeamMemberResponse::from).toList();
    }

    @PostMapping("/care-team")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_ASSIGN_STAFF + "')")
    public CareTeamMemberResponse assignStaff(@PathVariable Long customerId,
                                              @Valid @RequestBody AssignmentRequests.AssignStaff request) {
        return CareTeamMemberResponse.from(service.assignStaff(customerId, request));
    }

    @PostMapping("/care-team/{assignmentId}/end")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_ASSIGN_STAFF + "')")
    public CareTeamMemberResponse endStaff(@PathVariable Long customerId,
                                           @PathVariable Long assignmentId,
                                           @Valid @RequestBody(required = false) AssignmentRequests.End request) {
        return CareTeamMemberResponse.from(service.endStaff(customerId, assignmentId, request));
    }

    @GetMapping("/devices")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_READ + "')")
    public List<DeviceAssignmentResponse> devices(@PathVariable Long customerId) {
        return service.devices(customerId).stream().map(DeviceAssignmentResponse::ofPatient).toList();
    }

    @PostMapping("/devices")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_ASSIGN + "')")
    public DeviceAssignmentResponse assignDevice(@PathVariable Long customerId,
                                                 @Valid @RequestBody AssignmentRequests.AssignDevice request) {
        DeviceAssignmentResponse assigned = DeviceAssignmentResponse.ofPatient(service.assignDevice(customerId, request));
        audit.record("device_assignments", assigned.id(), "assign", null, java.util.Map.of("customerId", customerId));
        return assigned;
    }

    @PostMapping("/devices/{assignmentId}/return")
    @PreAuthorize("hasAuthority('" + Permissions.CUSTOMERS_ASSIGN + "')")
    public DeviceAssignmentResponse returnDevice(@PathVariable Long customerId,
                                                 @PathVariable Long assignmentId,
                                                 @Valid @RequestBody(required = false) AssignmentRequests.End request) {
        DeviceAssignmentResponse returned = DeviceAssignmentResponse.ofPatient(service.returnDevice(customerId, assignmentId, request));
        audit.record("device_assignments", assignmentId, "return", null, java.util.Map.of("customerId", customerId));
        return returned;
    }
}
