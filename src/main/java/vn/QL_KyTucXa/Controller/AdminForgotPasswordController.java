package vn.QL_KyTucXa.Controller;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.web.bind.annotation.*;
import vn.QL_KyTucXa.DTO.Api_Response;
import vn.QL_KyTucXa.Service.AdminForgotPasswordService;

import java.util.Map;

/**
 * API công khai (/api/auth/** đã được SecurityConfig cho phép) phục vụ khôi
 * phục mật khẩu Admin qua Telegram OTP.
 */
@RestController
@RequestMapping("/api/auth/admin-forgot-password")
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AdminForgotPasswordController {

    AdminForgotPasswordService adminForgotPasswordService;

    @PostMapping("/request-otp")
    public Api_Response<Map<String, Object>> requestOtp(@RequestBody(required = false) Map<String, String> body) {
        String username = body != null ? body.get("username") : null;
        return Api_Response.<Map<String, Object>>builder()
                .result(adminForgotPasswordService.requestOtp(username))
                .build();
    }

    @PostMapping("/reset")
    public Api_Response<String> resetPassword(@RequestBody(required = false) Map<String, String> body) {
        String resetId = body != null ? body.get("resetId") : null;
        String otpCode = body != null ? body.get("otpCode") : null;
        String newPassword = body != null ? body.get("newPassword") : null;
        String confirmPassword = body != null ? body.get("confirmPassword") : null;

        return Api_Response.<String>builder()
                .result(adminForgotPasswordService.resetPasswordWithOtp(resetId, otpCode, newPassword, confirmPassword))
                .build();
    }
}
