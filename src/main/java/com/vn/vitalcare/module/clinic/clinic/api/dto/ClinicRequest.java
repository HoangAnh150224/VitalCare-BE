package com.vn.vitalcare.module.clinic.clinic.api.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code POST /clinics} and {@code PUT /clinics/{id}} (SRS 3.18.2, 3.18.4): the same fields either way. */
public record ClinicRequest(
        @NotBlank(message = "Clinic name is required")
        @Size(max = 255, message = "Clinic name must be at most 255 characters")
        String name,

        @NotBlank(message = "Address is required")
        @Size(max = 500, message = "Address must be at most 500 characters")
        String address,

        @NotBlank(message = "Contact phone is required")
        @Pattern(regexp = "^\\+?(?=(?:\\D*\\d){8,15}\\D*$)[0-9\\s().-]+$",
                message = "Số điện thoại không hợp lệ. Vui lòng nhập một số khác")
        @Size(max = 50, message = "Phone must be at most 50 characters")
        // KAN-44: a Vietnamese mobile (0 + 9 digits) or landline (0 + 10 digits), or the same after +84,
        // separators allowed — the WalkInRequest pattern widened to the landline a clinic often lists.
        @Pattern(regexp = "^[\\s\\h.()-]*(?:\\+?84|0)[\\s\\h.()-]*[1-9](?:[\\s\\h.()-]*\\d){8,9}[\\s\\h.()-]*$",
                message = "Số điện thoại không hợp lệ. Vui lòng nhập một số khác")
        String contactPhone,

        @NotBlank(message = "Contact email is required")
        @Email(message = "Contact email is not valid")
        @Size(max = 255, message = "Email must be at most 255 characters")
        String contactEmail,

        @NotBlank(message = "Vui lòng nhập người liên hệ")
        @Size(max = 255, message = "Contact person must be at most 255 characters")
        String contactPerson,

        /** Required on create and update. An inactive clinic takes no new visits. */
        @NotBlank(message = "Vui lòng chọn trạng thái hoạt động")
        @Pattern(regexp = "^(OPERATING|INACTIVE)$", message = "Status must be OPERATING or INACTIVE")
        String operatingStatus) {
}
