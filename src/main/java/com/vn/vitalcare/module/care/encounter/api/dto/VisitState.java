package com.vn.vitalcare.module.care.encounter.api.dto;

import com.vn.vitalcare.module.care.appointment.service.VisitReturns;
import com.vn.vitalcare.domain.care.appointment.AppointmentStatus;
import java.util.List;

/**
 * The visit an encounter documents, as the doctor works it: where it stands
 * (in the room, out for services or another doctor, back in line) and what
 * it went out for. Null status for an encounter recorded without a visit.
 */
public record VisitState(Long appointmentId, AppointmentStatus status, Long doctorId, boolean returned,
                         List<VisitReturns.Task> tasks) {
}
