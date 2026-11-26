package com.vn.vitalcare.module.care.registration.service.impl;

import com.vn.vitalcare.module.care.customer.service.CustomerService;
import com.vn.vitalcare.module.care.registration.api.dto.OtpResponse;
import com.vn.vitalcare.module.care.registration.api.dto.ProfileMatch;
import com.vn.vitalcare.module.care.registration.api.dto.RegisterRequest;
import com.vn.vitalcare.domain.care.registration.VerificationPurpose;
import com.vn.vitalcare.module.care.registration.service.InvalidVerificationCodeException;
import com.vn.vitalcare.module.care.registration.service.PhoneCodes;
import com.vn.vitalcare.module.care.registration.service.RegistrationService;
import com.vn.vitalcare.module.security.auth.api.dto.TokenResponse;
import com.vn.vitalcare.module.security.auth.service.AuthService;
import com.vn.vitalcare.domain.security.user.User;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.phone.PhoneNumbers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The {@link RegistrationService} the application runs on. */
@Service
@Transactional(readOnly = true)
public class RegistrationServiceImpl implements RegistrationService {

    /** The initial role for self-registration; patient activation promotes it later. */
    public static final String GUEST_ROLE = "GUEST";

    /** BCrypt ignores — and the encoder refuses — anything past this many bytes. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final UserService userService;
    private final CustomerService customerService;
    private final AuthService authService;
    private final PhoneCodes codes;
    private final org.springframework.context.ApplicationEventPublisher events;

    public RegistrationServiceImpl(UserService userService,
                                   CustomerService customerService,
                                   AuthService authService,
                                   PhoneCodes codes,
                                   org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.userService = userService;
        this.customerService = customerService;
        this.authService = authService;
        this.codes = codes;
    }

    @Override
    @Transactional
    public OtpResponse requestCode(String rawPhone) {
        String phone = normalizeRegistrationPhone(rawPhone);
        // Said before a code is spent on it: the person is sent to recover the password instead.
        userService.requirePhoneUnregistered(phone);
        return codes.issue(phone, VerificationPurpose.REGISTER, phone);
    }

    @Override
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public List<ProfileMatch> checkCode(String rawPhone, String otp) {
        String phone = normalizeRegistrationPhone(rawPhone);
        codes.check(phone, VerificationPurpose.REGISTER, otp);
        return customerService.unclaimedWithPhone(phone).stream().map(ProfileMatch::from).toList();
    }

    @Override
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public TokenResponse register(RegisterRequest request) {
        String phone = normalizeRegistrationPhone(request.phone());
        if (request.fullName().trim().length() < 2) {
            throw new FieldValidationException("fullName", "Full name must contain at least 2 characters");
        }
        if (request.password().isBlank()) {
            throw new FieldValidationException("password", "Password cannot contain only spaces");
        }
        if (request.password().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new FieldValidationException("password", "Password is too long; use fewer accented letters");
        }

        codes.verify(phone, VerificationPurpose.REGISTER, request.otp());

        // UserService normalises the number and any email, and refuses either if
        // another account already holds it.
        User user = userService.createSelfRegistered(
                phone, request.email(), request.password(), request.fullName(), GUEST_ROLE);
        customerService.registerAccountProfile(user, request.claimProfileId(), request.dateOfBirth());
        // Told by SMS once this commits (RegistrationSms).
        events.publishEvent(new com.vn.vitalcare.module.care.registration.service.AccountRegistered(phone));
        return authService.signInVerified(user);
    }

    private static String normalize(String rawPhone) {
        return PhoneNumbers.normalize(rawPhone)
                .orElseThrow(() -> new FieldValidationException(
                        "phone", PhoneNumbers.problem(rawPhone).orElse("Not a valid Vietnamese phone number")));
    }

    private static String normalizeRegistrationPhone(String rawPhone) {
        String normalized = normalize(rawPhone);
        if (normalized.substring(3).chars().allMatch(digit -> digit == '0')) {
            throw new FieldValidationException("phone", "Phone number cannot be all zeros");
        }
        return normalized;
    }
}
