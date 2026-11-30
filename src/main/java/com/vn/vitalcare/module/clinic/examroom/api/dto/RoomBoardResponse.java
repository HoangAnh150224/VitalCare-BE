package com.vn.vitalcare.module.clinic.examroom.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vn.vitalcare.domain.care.appointment.Appointment;
import com.vn.vitalcare.domain.clinic.staff.Employee;
import com.vn.vitalcare.domain.clinic.examroom.ExamRoomStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One clinic's floor right now: every room, the doctor sitting in it this
 * session, who is inside and who is waiting for that doctor; and the doctors
 * whose patients are waiting with no room to be called into; and those at
 * the desk whose examination fee is not paid, who queue once it is (BF-02).
 */
public record RoomBoardResponse(
        UUID clinicId,
        OffsetDateTime at,
        List<RoomCard> rooms,
        List<DoctorQueue> withoutRoom,
        List<UnpaidVisit> awaitingPayment,
        /** BF-02 shared line: paid, checked in, no doctor yet; the first free room calls the first of them. */
        List<Visit> sharedQueue) {

    /** Checked in, fee not paid yet: who, and which doctor they will queue for. */
    public record UnpaidVisit(Visit visit, DoctorRef doctor) {
    }

    public record RoomCard(
            Long id,
            String code,
            String name,
            /** The department the room serves; null for a room outside any. */
            String department,
            ExamRoomStatus status,
            /** The doctor whose session puts them in this room now; null outside any session. */
            DoctorRef doctor,
            Visit current,
            List<Visit> waiting,
            /** This doctor's patients out of the room for ordered services or another doctor. */
            List<AwayVisit> away,
            @JsonProperty("_can")
            Map<String, Boolean> can) {
    }

    public record DoctorQueue(DoctorRef doctor, List<Visit> waiting, List<AwayVisit> away) {
    }

    /** Out of the room: who, and how much of what they went out for is done. */
    public record AwayVisit(Visit visit, int done, int total, List<String> pending) {
    }

    public record DoctorRef(Long id, String fullName, String specialty) {

        public static DoctorRef of(Employee doctor) {
            if (doctor == null) {
                return null;
            }
            return new DoctorRef(doctor.getId(), doctor.getUser().getFullName(), doctor.getSpecialty());
        }
    }

    public record Visit(
            Long appointmentId,
            Integer queueNumber,
            Long customerId,
            String patientName,
            String customerCode,
            OffsetDateTime checkedInAt,
            OffsetDateTime calledAt,
            /** Called before and not there: waits behind everybody not yet called. */
            boolean passedOver,
            /** Back from ordered services or sent by a colleague: called first. */
            boolean returned,
            /** The doctor who referred the patient here today, if any. */
            String referredBy,
            /** The department the patient came for; null when none was asked. */
            String department) {

        public static Visit of(Appointment appointment) {
            var customer = appointment.getCustomer();
            return new Visit(
                    appointment.getId(),
                    appointment.getQueueNumber(),
                    customer.getId(),
                    customer.getFullName(),
                    customer.getCustomerCode(),
                    appointment.getCheckedInAt(),
                    appointment.getCalledAt(),
                    appointment.getSkippedAt() != null,
                    appointment.getReturnedAt() != null,
                    appointment.getReferredFrom() == null || appointment.getReferredFrom().getEmployee() == null
                            ? null : appointment.getReferredFrom().getEmployee().getUser().getFullName(),
                    appointment.getDepartment());
        }
    }
}
