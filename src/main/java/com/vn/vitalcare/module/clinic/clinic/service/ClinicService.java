package com.vn.vitalcare.module.clinic.clinic.service;

import com.vn.vitalcare.module.clinic.clinic.api.dto.ClinicSummaryResponse;
import com.vn.vitalcare.module.clinic.clinic.api.dto.ClinicRequest;
import com.vn.vitalcare.module.clinic.clinic.repo.ClinicRepository;
import com.vn.vitalcare.domain.clinic.clinic.Clinic;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

public interface ClinicService {

    List<Clinic> listAll();

    Clinic get(UUID id);

    /** A new clinic, open, with no working hours yet: nothing can be booked there until they are set. */
    Clinic create(ClinicRequest request);

    Clinic update(UUID id, ClinicRequest request);

    void delete(UUID id);

    Clinic changeOperatingStatus(UUID id, String status);

    /**
     * The clinic, locked for the rest of the caller's transaction — what a
     * booking takes before counting a slot. See {@link ClinicRepository#findForUpdate}.
     */
    Clinic getForUpdate(UUID id);

    /** Active staff working at the clinic, for its row in the list. */
    long staffCount(UUID id);

    /** SRS 3.18.3: staff, devices and patients. */
    ClinicSummaryResponse summary(UUID id);

    ZoneId timeZone();

    /** Today, as the clinic counts days. */
    LocalDate today();

    /** The last day a slot may be booked for. */
    LocalDate lastBookableDate();

    boolean isWithinBookingWindow(LocalDate date);
}
