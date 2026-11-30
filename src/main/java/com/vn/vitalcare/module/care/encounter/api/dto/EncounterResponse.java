package com.vn.vitalcare.module.care.encounter.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vn.vitalcare.module.care.encounter.service.ClinicalEncounterService;
import com.vn.vitalcare.domain.care.encounter.ClinicalEncounter;
import com.vn.vitalcare.domain.care.encounter.EncounterStatus;
import com.vn.vitalcare.domain.clinic.staff.StaffType;
import com.vn.vitalcare.domain.care.encounter.VisitVitals;
import com.vn.vitalcare.module.security.rowlevel.service.RowLevelSecurity;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/** A clinical encounter as the API returns it. */
public record EncounterResponse(
        Long id,
        EncounterStatus status,
        PatientSummary patient,
        ClinicianSummary clinician,
        UUID clinicId,
        Long appointmentId,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt,
        /** Until when a completed encounter can still be edited (BR-27); null while in progress. */
        OffsetDateTime editableUntil,
        String chiefComplaint,
        String examinationFindings,
        /** Null when none were measured at the visit. */
        VisitVitals vitals,
        String clinicalNote,
        String diagnosis,
        String followUp,
        /** BF-07: the doctor's word once the service results are in; null until then. */
        String finalConclusion,
        String consultationNotes,
        OffsetDateTime consultedAt,
        /** What the caller may do to this row; see {@code DeviceResponse}. */
        @JsonProperty("_can")
        Map<String, Boolean> can) {

    public record PatientSummary(Long id, String customerCode, String fullName) {
    }

    public record ClinicianSummary(Long id, String fullName, StaffType staffType) {
    }

    public static EncounterResponse from(ClinicalEncounter encounter, RowLevelSecurity rowLevel) {
        var customer = encounter.getCustomer();
        var employee = encounter.getEmployee();
        return new EncounterResponse(
                encounter.getId(),
                encounter.getStatus(),
                new PatientSummary(customer.getId(), customer.getCustomerCode(), customer.getFullName()),
                employee == null ? null
                        : new ClinicianSummary(employee.getId(), employee.getUser().getFullName(), employee.getStaffType()),
                encounter.getClinicId(),
                // The id only: it reads off the proxy without loading the appointment.
                encounter.getAppointment() == null ? null : encounter.getAppointment().getId(),
                encounter.getStartedAt(),
                encounter.getEndedAt(),
                encounter.getEndedAt() == null ? null : encounter.getEndedAt().plus(ClinicalEncounterService.EDIT_WINDOW),
                encounter.getChiefComplaint(),
                encounter.getExaminationFindings(),
                encounter.getVitals(),
                encounter.getClinicalNote(),
                encounter.getDiagnosis(),
                encounter.getFollowUp(),
                encounter.getFinalConclusion(),
                encounter.getConsultationNotes(),
                encounter.getConsultedAt(),
                rowLevel == null ? Map.of() : rowLevel.capabilities(encounter));
    }
}
