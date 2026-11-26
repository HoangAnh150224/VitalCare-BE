package com.vn.vitalcare.module.care.registration.service.impl;

import com.vn.vitalcare.module.care.registration.api.dto.OtpResponse;
import com.vn.vitalcare.module.care.registration.api.dto.PasswordResetRequest;
import com.vn.vitalcare.domain.care.registration.VerificationPurpose;
import com.vn.vitalcare.module.care.registration.service.InvalidVerificationCodeException;
import com.vn.vitalcare.module.care.registration.service.PasswordResetService;
import com.vn.vitalcare.module.care.registration.service.PhoneCodes;
import com.vn.vitalcare.domain.security.user.User;
import com.vn.vitalcare.module.security.user.service.UserService;
import com.vn.vitalcare.shared.exception.FieldValidationException;
import com.vn.vitalcare.shared.phone.PhoneNumbers;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The {@link PasswordResetService} the application runs on. */
@Service
@Transactional(readOnly = true)
public class PasswordResetServiceImpl implements PasswordResetService {

    /** BCrypt ignores — and the encoder refuses — anything past this many bytes. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final PhoneCodes codes;
    private final UserService userService;

    public PasswordResetServiceImpl(PhoneCodes codes, UserService userService) {
        this.codes = codes;
        this.userService = userService;
    }

    @Override
    @Transactional
    public OtpResponse requestCode(String rawPhone) {
        String phone = normalize(rawPhone);
        // The code goes by SMS to the number itself, and only if it has an account.
        return codes.issue(phone, VerificationPurpose.RESET_PASSWORD, account(phone).isPresent() ? phone : null);
    }

    @Override
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public void checkCode(String rawPhone, String otp) {
        codes.check(normalize(rawPhone), VerificationPurpose.RESET_PASSWORD, otp);
    }

    @Override
    @Transactional(noRollbackFor = InvalidVerificationCodeException.class)
    public void reset(PasswordResetRequest request) {
        String phone = normalize(request.phone());
        if (request.newPassword().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new FieldValidationException("newPassword", "Password is too long; use fewer accented letters");
        }

        codes.verify(phone, VerificationPurpose.RESET_PASSWORD, request.otp());

        // A code is only ever sent for a number with such an account, so this
        // misses only if the account was disabled or deleted since; that
        // answers like a bad code rather than saying which.
        User user = account(phone).orElseThrow(InvalidVerificationCodeException::new);
        userService.setPassword(user.getId(), request.newPassword());
    }

    private Optional<User> account(String phone) {
        return userService.findForAuthentication(phone).filter(User::canSignIn);
    }

    /** Unreachable through HTTP: the DTO pattern only admits numbers that normalise. */
    private static String normalize(String raw) {
        return PhoneNumbers.normalize(raw)
                .orElseThrow(() -> new FieldValidationException("phone", "Not a valid Vietnamese phone number"));
    }
}
