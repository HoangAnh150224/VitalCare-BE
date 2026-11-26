package com.vn.vitalcare.domain.care.appointment;

import com.vn.vitalcare.domain.clinic.examroom.ExamRoom;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Where a registered visit stands.
 *
 * <p>Booked, then checked in at the desk, then ready for examination once
 * the examination fee is paid too (BR-04) — waiting in the queue — then
 * called into an examination room, then completed. The two other ways out of
 * {@link #BOOKED} are final: a cancelled visit and one the patient never came
 * to both stay as they are, and give their place in the day back (BR-01).
 */
public enum AppointmentStatus {

    /** Holds one of the day's places; the patient has not checked in yet. */
    BOOKED("booked"),

    /** At the desk and checked in, the examination fee not paid yet: not in the queue. */
    CHECKED_IN("checked_in"),

    /** Checked in and paid (BR-04): in the queue, ordered by when it got here (BR-05). */
    READY_FOR_EXAMINATION("ready_for_examination"),

    /** Called into an examination room and being seen; see {@code ExamRoom}. */
    IN_EXAM("in_exam"),

    /**
     * Out of the room for what the doctor asked for: ordered services, or
     * another doctor the same day. The encounter stays open; once nothing is
     * left to do the visit returns to its doctor's queue, at the front.
     */
    AWAITING_RESULTS("awaiting_results"),

    COMPLETED("completed"),

    CANCELLED("cancelled"),

    NO_SHOW("no_show");

    private final String value;

    AppointmentStatus(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static AppointmentStatus from(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        // The name before the spec's: older clients still filter by it.
        if ("scheduled".equalsIgnoreCase(raw.trim())) {
            return BOOKED;
        }
        for (AppointmentStatus status : values()) {
            if (status.value.equalsIgnoreCase(raw) || status.name().equalsIgnoreCase(raw)) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown appointment status: " + raw);
    }
}
