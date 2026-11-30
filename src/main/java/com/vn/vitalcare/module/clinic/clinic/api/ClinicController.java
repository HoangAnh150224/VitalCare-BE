package com.vn.vitalcare.module.clinic.clinic.api;

import com.vn.vitalcare.module.clinic.clinic.api.dto.ClinicSummaryResponse;
import com.vn.vitalcare.module.clinic.clinic.api.dto.ClinicRequest;
import com.vn.vitalcare.module.clinic.clinic.api.dto.ClinicResponse;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import com.vn.vitalcare.shared.security.Permissions;
import com.vn.vitalcare.shared.web.ListResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/clinics} — where to book, when it is open, and what is free.
 *
 * <p>Reading needs no permission beyond being signed in: which clinics exist,
 * their hours and their free slots are what a clinic puts on its front door,
 * and every booking screen needs them. Changing the hours needs
 * {@code clinics:write}.
 */
@RestController
@RequestMapping("/api/clinics")
public class ClinicController {

    private final ClinicService service;

    public ClinicController(ClinicService service) {
        this.service = service;
    }

    /**
     * Unpaged: the list is short and every caller wants all of it.
     * {@code ?operatingStatus=OPERATING} is what a booking picker asks for (KAN-47): a clinic
     * that has stopped operating is not offered, and booking it is refused anyway.
     */
    @GetMapping
    public ResponseEntity<List<ClinicResponse>> list(
            @org.springframework.web.bind.annotation.RequestParam(required = false) String operatingStatus) {
        // ponytail: one count per clinic; a grouped query if the list ever grows long.
        List<ClinicResponse> rows = service.listAll().stream()
                .filter(clinic -> operatingStatus == null || operatingStatus.equals(clinic.getOperatingStatus()))
                .map(clinic -> ClinicResponse.from(clinic, service.staffCount(clinic.getClinicId()))).toList();
        return ListResponse.of(rows, rows.size());
    }

    @GetMapping("/{id}")
    public ClinicResponse get(@PathVariable UUID id) {
        return ClinicResponse.from(service.get(id), service.staffCount(id));
    }

    @GetMapping("/{id}/summary")
    @PreAuthorize("hasAuthority('" + Permissions.CLINICS_READ + "')")
    public ClinicSummaryResponse summary(@PathVariable UUID id) {
        return service.summary(id);
    }

    /** SRS 3.18.2 / 3.18.4: creating and editing a clinic is the System Administrator's (clinics:write). */
    @PostMapping
    @PreAuthorize("hasAuthority('" + Permissions.CLINICS_WRITE + "')")
    public ResponseEntity<ClinicResponse> create(@Valid @RequestBody ClinicRequest request) {
        Clinic created = service.create(request);
        return ResponseEntity.created(URI.create("/api/clinics/" + created.getClinicId()))
                .body(ClinicResponse.from(created));
    }

    @RequestMapping(value = "/{id}", method = {RequestMethod.PATCH, RequestMethod.PUT})
    @PreAuthorize("hasAuthority('" + Permissions.CLINICS_WRITE + "')")
    public ClinicResponse update(@PathVariable UUID id, @Valid @RequestBody ClinicRequest request) {
        return ClinicResponse.from(service.update(id, request));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('" + Permissions.CLINICS_WRITE + "')")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }

    public record StatusRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Pattern(regexp = "OPERATING|INACTIVE") String operatingStatus) {}

    @org.springframework.web.bind.annotation.PatchMapping("/{id}/operating-status")
    @PreAuthorize("hasAuthority('" + Permissions.CLINICS_WRITE + "')")
    public ClinicResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return ClinicResponse.from(service.changeOperatingStatus(id, request.operatingStatus()));
    }
}
