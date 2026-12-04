package vn.QL_KyTucXa.Service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import vn.QL_KyTucXa.Config.TelegramProperties;
import vn.QL_KyTucXa.Entity.Role;
import vn.QL_KyTucXa.Entity.User;
import vn.QL_KyTucXa.Exception.AppException;
import vn.QL_KyTucXa.Repository.User_Repository;

import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminForgotPasswordServiceTest {

    @Mock
    User_Repository userRepository;

    @Mock
    PasswordEncoder passwordEncoder;

    @Mock
    TelegramProperties telegramProperties;

    @Mock
    TelegramService telegramService;

    @Mock
    HttpRequestClientInfoResolver clientInfoResolver;

    @InjectMocks
    AdminForgotPasswordService service;

    private User lockedAdmin;
    private User studentUser;

    @BeforeEach
    void setUp() {
        Role adminRole = Role.builder().roleId("r-admin").roleCode("ADMIN").build();
        Role studentRole = Role.builder().roleId("r-sv").roleCode("STUDENT").build();

        lockedAdmin = User.builder()
                .userId("u-admin")
                .username("admin")
                .passwordHash("old-hash")
                .telegramChatId("6269527548")
                .role(adminRole)
                .status("LOCKED")
                .failedLoginAttempts(5)
                .build();

        studentUser = User.builder()
                .userId("u-sv")
                .username("sinhvien")
                .role(studentRole)
                .status("ACTIVE")
                .build();
    }

    @Test
    @DisplayName("requestOtp - Thành công với tài khoản ADMIN bị LOCKED, gửi OTP 6 số qua Telegram")
    void requestOtp_lockedAdmin_success() {
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(lockedAdmin));
        when(telegramProperties.isConfigured()).thenReturn(true);
        when(clientInfoResolver.getClientIpAddress()).thenReturn("127.0.0.1");
        when(clientInfoResolver.getClientUserAgent()).thenReturn("Chrome");

        Map<String, Object> result = service.requestOtp("admin");

        assertThat(result.get("resetId")).isNotNull();
        assertThat(result.get("maskedChatId")).isEqualTo("****7548");

        ArgumentCaptor<String> msgCaptor = ArgumentCaptor.forClass(String.class);
        verify(telegramService).sendMessage(eq("6269527548"), msgCaptor.capture());
        assertThat(msgCaptor.getValue()).contains("KHÔI PHỤC MẬT KHẨU ADMIN");
        assertThat(msgCaptor.getValue()).containsPattern("<code>\\d{6}</code>");
    }

    @Test
    @DisplayName("requestOtp - Từ chối nếu không phải tài khoản ADMIN")
    void requestOtp_nonAdmin_throws() {
        when(userRepository.findByUsername("sinhvien")).thenReturn(Optional.of(studentUser));

        AppException ex = assertThrows(AppException.class, () -> service.requestOtp("sinhvien"));
        assertThat(ex.getMessage()).contains("ADMIN");
        verifyNoInteractions(telegramService);
    }

    @Test
    @DisplayName("requestOtp - Chặn gửi lại OTP liên tiếp trong 60 giây")
    void requestOtp_cooldown_throws() {
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(lockedAdmin));
        when(telegramProperties.isConfigured()).thenReturn(true);
        when(clientInfoResolver.getClientIpAddress()).thenReturn("127.0.0.1");
        when(clientInfoResolver.getClientUserAgent()).thenReturn("Chrome");

        service.requestOtp("admin");
        AppException ex = assertThrows(AppException.class, () -> service.requestOtp("admin"));
        assertThat(ex.getMessage()).contains("60 giây");
    }

    @Test
    @DisplayName("resetPasswordWithOtp - Đúng OTP sẽ đổi mật khẩu, reset failedAttempts=0 và mở khóa LOCKED -> ACTIVE")
    void resetPasswordWithOtp_successUnlocksAdmin() {
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(lockedAdmin));
        when(telegramProperties.isConfigured()).thenReturn(true);
        when(clientInfoResolver.getClientIpAddress()).thenReturn("127.0.0.1");
        when(clientInfoResolver.getClientUserAgent()).thenReturn("Chrome");

        Map<String, Object> reqResult = service.requestOtp("admin");
        String resetId = (String) reqResult.get("resetId");

        ArgumentCaptor<String> msgCaptor = ArgumentCaptor.forClass(String.class);
        verify(telegramService).sendMessage(eq("6269527548"), msgCaptor.capture());
        Matcher m = Pattern.compile("<code>(\\d{6})</code>").matcher(msgCaptor.getValue());
        assertThat(m.find()).isTrue();
        String otp = m.group(1);

        when(userRepository.findById("u-admin")).thenReturn(Optional.of(lockedAdmin));
        when(passwordEncoder.encode("newPass123")).thenReturn("encoded-new-hash");

        String res = service.resetPasswordWithOtp(resetId, otp, "newPass123", "newPass123");

        assertThat(res).contains("thành công");
        assertThat(lockedAdmin.getPasswordHash()).isEqualTo("encoded-new-hash");
        assertThat(lockedAdmin.getStatus()).isEqualTo("ACTIVE");
        assertThat(lockedAdmin.getFailedLoginAttempts()).isEqualTo(0);
        verify(userRepository).save(lockedAdmin);

        // OTP chỉ dùng 1 lần
        assertThrows(AppException.class, () -> service.resetPasswordWithOtp(resetId, otp, "newPass123", "newPass123"));
    }

    @Test
    @DisplayName("resetPasswordWithOtp - Nhập sai OTP quá 5 lần tự hủy phiên khôi phục")
    void resetPasswordWithOtp_wrongOtp5Times_cancelsSession() {
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(lockedAdmin));
        when(telegramProperties.isConfigured()).thenReturn(true);
        when(clientInfoResolver.getClientIpAddress()).thenReturn("127.0.0.1");
        when(clientInfoResolver.getClientUserAgent()).thenReturn("Chrome");

        String resetId = (String) service.requestOtp("admin").get("resetId");

        for (int i = 0; i < 4; i++) {
            AppException ex = assertThrows(AppException.class,
                    () -> service.resetPasswordWithOtp(resetId, "wrong0", "newPass123", "newPass123"));
            assertThat(ex.getMessage()).contains("còn");
        }

        AppException fifthEx = assertThrows(AppException.class,
                () -> service.resetPasswordWithOtp(resetId, "wrong0", "newPass123", "newPass123"));
        assertThat(fifthEx.getMessage()).contains("quá 5 lần");

        AppException afterEx = assertThrows(AppException.class,
                () -> service.resetPasswordWithOtp(resetId, "wrong0", "newPass123", "newPass123"));
        assertThat(afterEx.getMessage()).contains("không tồn tại hoặc đã hết hạn");
    }
}
