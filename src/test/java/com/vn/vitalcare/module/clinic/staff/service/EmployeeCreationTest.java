package com.vn.vitalcare.module.clinic.staff.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.vn.vitalcare.module.iomt.assignment.repo.MonitoringAssignmentRepository;
import com.vn.vitalcare.module.clinic.clinic.service.ClinicService;
import com.vn.vitalcare.module.clinic.staff.api.dto.EmployeeCreateRequest;
import com.vn.vitalcare.module.clinic.staff.repo.EmployeeRepository;
import com.vn.vitalcare.module.clinic.staff.repo.StaffMembershipRepository;
import com.vn.vitalcare.module.clinic.staff.service.impl.EmployeeServiceImpl;
import com.vn.vitalcare.domain.iomt.alert.*;

import com.vn.vitalcare.domain.care.appointment.*;

import com.vn.vitalcare.domain.iomt.assignment.*;

import com.vn.vitalcare.domain.security.audit.*;

import com.vn.vitalcare.domain.system.chat.*;

import com.vn.vitalcare.domain.clinic.clinic.*;

import com.vn.vitalcare.domain.care.encounter.*;

import com.vn.vitalcare.domain.care.customer.*;

import com.vn.vitalcare.domain.iomt.device.*;

import com.vn.vitalcare.domain.clinic.schedule.*;

import com.vn.vitalcare.domain.iomt.sharing.*;

import com.vn.vitalcare.domain.clinic.staff.*;

import com.vn.vitalcare.domain.clinic.examroom.*;

import com.vn.vitalcare.domain.system.firstaid.*;

import com.vn.vitalcare.domain.billing.invoice.*;

import com.vn.vitalcare.domain.iomt.vitals.*;

import com.vn.vitalcare.domain.care.medicalrecord.*;

import com.vn.vitalcare.domain.billing.catalog.*;

import com.vn.vitalcare.domain.iomt.monitoring.*;

import com.vn.vitalcare.domain.system.notification.*;

import com.vn.vitalcare.domain.care.results.*;

import com.vn.vitalcare.domain.care.serviceorder.*;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import com.vn.vitalcare.domain.security.user.User;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.exception.ApiExceptionHandler;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.exception.ResourceNotFoundException;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

class EmployeeCreationTest {
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final UserService users = mock(UserService.class);
    private final ClinicService clinics = mock(ClinicService.class);
    private final StaffMembershipRepository memberships = mock(StaffMembershipRepository.class);
    private final RowLevelSecurity rowLevel = mock(RowLevelSecurity.class);
    private final EmployeeServiceImpl service = new EmployeeServiceImpl(employees,
            mock(MonitoringAssignmentRepository.class), memberships, users, clinics,
            mock(ClinicScope.class), rowLevel, mock(ApplicationEventPublisher.class), Clock.systemUTC());
    private final UUID clinicId = UUID.randomUUID();

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private void signIn(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("caller", "unused",
                        AuthorityUtils.createAuthorityList(authorities)));
    }

    private EmployeeCreateRequest request(StaffType type, UUID clinic) {
        return new EmployeeCreateRequest("0901234567", "Test Staff", "password123",
                type, null, null, null, null, clinic);
    }

    @ParameterizedTest
    @EnumSource(value = StaffType.class, names = {"DOCTOR", "RECEPTIONIST"})
    void systemAdminCannotCreateOtherStaffEvenWithClinicAdminRole(StaffType type) {
        signIn("ROLE_ADMIN", "ROLE_CLINIC_ADMIN", "employees:write", "clinics:write");
        var error = assertThrows(AuthorizationDeniedException.class,
                () -> service.create(request(type, clinicId)));
        assertEquals(HttpStatus.FORBIDDEN, new ApiExceptionHandler().handleAccessDenied(error).getStatusCode());
        verifyNoInteractions(users, employees, memberships, clinics);
    }

    @Test
    void transferRejectsMissingReasonBeforeChangingAnything() {
        for (String reason : new String[] { null, "", "   " }) {
            var error = assertThrows(com.vn.vitalcare.shared.exception.FieldValidationException.class,
                    () -> service.transfer(1L, java.util.UUID.randomUUID(), reason));
            assertTrue(error.getMessage().contains("Vui lòng nhập lý do chuyển cơ sở."));
        }
        verifyNoInteractions(employees);
    }

    @Test
    void endMembershipRejectsInvalidReasonBeforeChangingAnything() {
        for (String reason : new String[] { null, "", "   ", "\t\n", "x".repeat(501) }) {
            assertThrows(FieldValidationException.class, () -> service.endMembership(1L, reason));
        }
        verifyNoInteractions(employees, users, memberships, rowLevel);
    }

    @Test
    void endRequestRequiresReasonAndAcceptsValidReason() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (String reason : new String[] { null, "", "   ", "x".repeat(501) }) {
                assertFalse(validator.validate(new com.vn.vitalcare.module.clinic.staff.api.StaffMembershipController.EndRequest(reason)).isEmpty());
            }
            assertTrue(validator.validate(new com.vn.vitalcare.module.clinic.staff.api.StaffMembershipController.EndRequest("Nghỉ việc theo nguyện vọng")).isEmpty());
        }
    }

    @Test
    void retiredClinicAdministratorCannotBeUpdated() {
        Employee employee = new Employee();
        employee.setStaffType(StaffType.CLINIC_ADMIN);
        employee.setStatus(EmployeeStatus.INACTIVE);
        when(employees.findForUpdate(42L)).thenReturn(java.util.Optional.of(employee));
        when(employees.exists((org.springframework.data.jpa.domain.Specification<Employee>) null)).thenReturn(true);
        var request = mock(com.vn.vitalcare.module.clinic.staff.api.dto.EmployeePatchRequest.class);
        var error = assertThrows(com.vn.vitalcare.shared.exception.ConflictException.class,
                () -> service.update(42L, request));
        assertEquals("Quản trị viên đã nghỉ việc.", error.getMessage());
        verify(employees, never()).persist(any());
        verifyNoInteractions(users);
    }

    @Test
    void clinicAdminRequiresExplicitClinic() {
        signIn("ROLE_ADMIN", "employees:write", "clinics:write");
        assertThrows(FieldValidationException.class,
                () -> service.create(request(StaffType.CLINIC_ADMIN, null)));
        verifyNoInteractions(users, employees, memberships, clinics);
    }

    @Test
    void cannotCreateClinicAdminWithoutClinicManagementPermission() {
        signIn("ROLE_CLINIC_ADMIN", "employees:write");
        assertThrows(AuthorizationDeniedException.class,
                () -> service.create(request(StaffType.CLINIC_ADMIN, clinicId)));
        verifyNoInteractions(users, employees, memberships, clinics);
    }

    @Test
    void missingClinicDoesNotCreateAnAccount() {
        signIn("ROLE_ADMIN", "employees:write", "clinics:write");
        when(clinics.get(clinicId)).thenThrow(new ResourceNotFoundException("Clinic", clinicId));
        assertThrows(ResourceNotFoundException.class,
                () -> service.create(request(StaffType.CLINIC_ADMIN, clinicId)));
        verifyNoInteractions(users, employees, memberships);
    }

    @Test
    void systemAdminCanCreateClinicAdmin() {
        signIn("ROLE_ADMIN", "employees:write", "clinics:write");
        assertCreates(StaffType.CLINIC_ADMIN);
    }

    @ParameterizedTest
    @EnumSource(value = StaffType.class, names = {"DOCTOR", "RECEPTIONIST"})
    void clinicAdminCanStillCreateClinicStaff(StaffType type) {
        signIn("ROLE_CLINIC_ADMIN", "employees:write");
        assertCreates(type);
    }

    private void assertCreates(StaffType type) {

        Clinic clinic = mock(Clinic.class);
        User user = mock(User.class);
        when(clinics.get(clinicId)).thenReturn(clinic);
        when(users.createStaffAccount("0901234567", "password123", "Test Staff", type.roleCode()))
                .thenReturn(user);
        when(employees.persist(any(Employee.class))).thenAnswer(invocation -> {
            Employee employee = invocation.getArgument(0);
            ReflectionTestUtils.setField(employee, "id", 42L);
            return employee;
        });
        Employee created = service.create(request(type, clinicId));
        assertEquals(type, created.getStaffType());
        assertSame(clinic, created.getClinic());
        assertSame(user, created.getUser());
        if (type == StaffType.CLINIC_ADMIN) {
            verify(rowLevel, never()).checkWritable(any());
        } else {
            verify(rowLevel).checkWritable(created);
        }
        verify(memberships).save(any(StaffMembership.class));
    }

    @Test
    void systemAdminMayGrantDoctorAndReceptionistWithoutEmployeeWrite() {
        signIn("ROLE_ADMIN", "clinic_roles:write");
        Employee employee = roleEmployee(java.util.Set.of("DOCTOR"));
        service.setClinicRoles(42L, java.util.Set.of("DOCTOR", "MANAGER"));
        verify(users).replaceRolesWithin(eq(7L), any(), eq(java.util.Set.of("DOCTOR", "MANAGER")));
    }

    @Test
    void lastClinicAdminCannotBeRemoved() {
        signIn("ROLE_ADMIN", "clinic_roles:write");
        roleEmployee(java.util.Set.of("CLINIC_ADMIN"));
        assertThrows(com.vn.vitalcare.shared.exception.ConflictException.class,
                () -> service.setClinicRoles(42L, java.util.Set.of("DOCTOR")));
        verify(users, never()).replaceRolesWithin(any(), any(), any());
    }

    @Test
    void doctorCannotGrantRolesEvenWithWritePermission() {
        signIn("ROLE_DOCTOR", "employees:write", "clinic_roles:write");
        roleEmployee(java.util.Set.of("DOCTOR"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.setClinicRoles(42L, java.util.Set.of("DOCTOR", "MANAGER")));
        verify(users, never()).replaceRolesWithin(any(), any(), any());
    }

    private Employee roleEmployee(java.util.Set<String> roles) {
        Employee employee = new Employee();
        User user = mock(User.class);
        when(user.getId()).thenReturn(7L);
        when(user.roleCodes()).thenReturn(roles);
        employee.setUser(user);
        Clinic clinic = mock(Clinic.class);
        when(clinic.getClinicId()).thenReturn(clinicId);
        employee.setClinic(clinic);
        when(rowLevel.byId(Employee.class, com.vn.vitalcare.shared.security.rowlevel.Action.WRITE, 42L))
                .thenReturn((root, query, cb) -> cb.conjunction());
        when(employees.findOne((org.springframework.data.jpa.domain.Specification<Employee>) any()))
                .thenReturn(java.util.Optional.of(employee));
        when(employees.lockRoleClinic(any())).thenReturn(java.util.Optional.of(clinic));
        return employee;
    }

    @Test
    void softDeleteRetainsEmployeeAndDisablesSignIn() {
        signIn("ROLE_ADMIN", "clinics:write");
        Employee employee = new Employee();
        ReflectionTestUtils.setField(employee, "id", 42L);
        employee.setStaffType(StaffType.CLINIC_ADMIN);
        employee.setStatus(EmployeeStatus.ACTIVE);
        User user = mock(User.class);
        when(user.getId()).thenReturn(7L);
        employee.setUser(user);
        when(employees.findForUpdate(42L)).thenReturn(java.util.Optional.of(employee));
        when(employees.exists((org.springframework.data.jpa.domain.Specification<Employee>) null)).thenReturn(true);
        when(employees.persist(employee)).thenReturn(employee);

        assertSame(employee, service.deleteClinicAdministrator(42L));
        assertTrue(employee.isDeleted());
        assertEquals(EmployeeStatus.INACTIVE, employee.getStatus());
        verify(users).setSignInAllowed(7L, false);
        verify(employees).persist(employee);
    }

    @Test
    void clinicStaffCannotDeleteClinicAdministrator() {
        signIn("ROLE_CLINIC_ADMIN", "employees:write");
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.deleteClinicAdministrator(42L));
        verifyNoInteractions(employees, users);
    }

    @Test
    void adminEditUpdatesLoginDetailsWithoutResettingPasswordWhenOmitted() {
        signIn("ROLE_ADMIN", "clinics:write");
        Employee employee = new Employee();
        employee.setStaffType(StaffType.CLINIC_ADMIN);
        User user = mock(User.class);
        when(user.getId()).thenReturn(7L);
        employee.setUser(user);
        when(employees.findForUpdate(42L)).thenReturn(java.util.Optional.of(employee));
        when(employees.exists((org.springframework.data.jpa.domain.Specification<Employee>) any())).thenReturn(true);
        when(employees.findOne((org.springframework.data.jpa.domain.Specification<Employee>) any()))
                .thenReturn(java.util.Optional.of(employee));
        when(rowLevel.byId(Employee.class, com.vn.vitalcare.shared.security.rowlevel.Action.WRITE, 42L))
                .thenReturn((root, query, cb) -> cb.conjunction());
        when(employees.persist(employee)).thenReturn(employee);
        service.update(42L, new com.vn.vitalcare.module.clinic.staff.api.dto.EmployeePatchRequest(
                null, null, null, null, null, "0901234567", " Updated Name ", null, null));
        verify(users).update(7L, new com.vn.vitalcare.module.security.user.api.dto.UserPatchRequest(
                "0901234567", null, "Updated Name", null, null));
        verify(users, never()).setPassword(any(), any());
    }
}
