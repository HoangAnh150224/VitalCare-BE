package com.vn.vitalcare.module.clinic.staff.api;

import com.vn.vitalcare.module.clinic.staff.api.dto.EmployeeCreateRequest;
import com.vn.vitalcare.module.clinic.staff.api.dto.EmployeePatchRequest;
import com.vn.vitalcare.module.clinic.staff.api.dto.EmployeeResponse;
import com.vn.vitalcare.module.clinic.staff.service.EmployeeService;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.shared.security.Permissions;
import com.vn.vitalcare.shared.web.ListParams;
import com.vn.vitalcare.shared.web.ListResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/employees} — clinical staff.
 *
 * <p>Clinic administrators can be soft-deleted; referenced history is retained.
 */
@RestController
@RequestMapping("/api/employees")
public class EmployeeController {

    private final EmployeeService service;
    private final RowLevelSecurity rowLevel;

    public EmployeeController(EmployeeService service, RowLevelSecurity rowLevel) {
        this.service = service;
        this.rowLevel = rowLevel;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('" + Permissions.EMPLOYEES_READ + "')")
    public ResponseEntity<List<EmployeeResponse>> list(@RequestParam MultiValueMap<String, String> query) {
        ListParams params = new ListParams(query);

        List<Long> ids = params.ids();
        if (!ids.isEmpty()) {
            List<EmployeeResponse> rows = service.getMany(ids).stream().map(employee -> EmployeeResponse.from(employee, rowLevel)).toList();
            return ListResponse.of(rows, rows.size());
        }

        Page<Employee> page = service.list(params);
        return ListResponse.of(page.map(employee -> EmployeeResponse.from(employee, rowLevel)).getContent(), page.getTotalElements());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('" + Permissions.EMPLOYEES_READ + "')")
    public EmployeeResponse get(@PathVariable Long id) {
        return EmployeeResponse.from(service.get(id), rowLevel);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('" + Permissions.EMPLOYEES_WRITE + "') or hasAuthority('"
            + Permissions.CLINICS_WRITE + "')")
    public ResponseEntity<EmployeeResponse> create(@Valid @RequestBody EmployeeCreateRequest request) {
        Employee created = service.create(request);
        return ResponseEntity
                .created(URI.create("/api/employees/" + created.getId()))
                .body(EmployeeResponse.from(created, rowLevel));
    }

    @RequestMapping(value = "/{id}", method = {RequestMethod.PATCH, RequestMethod.PUT})
    @PreAuthorize("hasAuthority('" + Permissions.EMPLOYEES_WRITE + "') or (hasRole('ADMIN') and hasAuthority('" + Permissions.CLINICS_WRITE + "'))")
    public EmployeeResponse update(@PathVariable Long id, @Valid @RequestBody EmployeePatchRequest request) {
        return EmployeeResponse.from(service.update(id, request), rowLevel);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('" + Permissions.CLINICS_WRITE + "')")
    public EmployeeResponse delete(@PathVariable Long id) {
        return EmployeeResponse.from(service.deleteClinicAdministrator(id));
    }
}
