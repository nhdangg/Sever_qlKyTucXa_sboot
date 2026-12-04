package vn.QL_KyTucXa.Service;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.QL_KyTucXa.Config.TelegramProperties;
import vn.QL_KyTucXa.Entity.User;
import vn.QL_KyTucXa.Exception.AppException;
import vn.QL_KyTucXa.Exception.ErrorCode;
import vn.QL_KyTucXa.Repository.User_Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Luồng khôi phục mật khẩu & mở khóa tài khoản Quản trị viên (ADMIN) độc lập qua Telegram OTP.
 * Không làm thay đổi Entity, Repository hay luồng xác thực hiện có.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AdminForgotPasswordService {

    static final int OTP_EXPIRY_MINUTES = 5;
    static final int RESEND_COOLDOWN_SECONDS = 60;
    static final int MAX_OTP_ATTEMPTS = 5;
    static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy");
    static final SecureRandom SECURE_RANDOM = new SecureRandom();

    User_Repository userRepository;
    PasswordEncoder passwordEncoder;
    TelegramProperties telegramProperties;
    TelegramService telegramService;
    HttpRequestClientInfoResolver clientInfoResolver;

    @Autowired(required = false)
    @lombok.experimental.NonFinal
    RefreshTokenService refreshTokenService;

    @Autowired(required = false)
    @lombok.experimental.NonFinal
    AuditLog_Service auditLogService;

    Map<String, OtpSession> otpSessions = new ConcurrentHashMap<>();

    @Data
    @AllArgsConstructor
    static class OtpSession {
        String resetId;
        String userId;
        String username;
        String telegramChatId;
        String otpCode;
        LocalDateTime createdAt;
        LocalDateTime expiresAt;
        int failedAttempts;
    }

    /**
     * Bước 1: Tạo mã OTP 6 số và gửi về Telegram Chat ID đã liên kết của tài khoản ADMIN.
     */
    public Map<String, Object> requestOtp(String rawUsername) {
        String username = rawUsername != null ? rawUsername.trim() : "";
        if (username.isBlank()) {
            throw new AppException(ErrorCode.USERNAME_BLANK);
        }

        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new AppException(ErrorCode.OPERATION_FAILED,
                        "Không tìm thấy tài khoản Quản trị viên phù hợp"));

        boolean isAdmin = "admin".equalsIgnoreCase(user.getUsername())
                || (user.getRole() != null && "ADMIN".equalsIgnoreCase(user.getRole().getRoleCode()));
        if (!isAdmin) {
            throw new AppException(ErrorCode.OPERATION_FAILED,
                    "Chức năng khôi phục qua Telegram chỉ áp dụng cho tài khoản Quản trị viên (ADMIN)");
        }

        if ("INACTIVE".equalsIgnoreCase(user.getStatus()) || "DELETED".equalsIgnoreCase(user.getStatus())) {
            throw new AppException(ErrorCode.OPERATION_FAILED,
                    "Tài khoản đã bị vô hiệu hóa, không thể khôi phục mật khẩu");
        }

        String targetChatId = (user.getTelegramChatId() != null && !user.getTelegramChatId().isBlank())
                ? user.getTelegramChatId().trim()
                : telegramProperties.getAdminChatId();

        if (!telegramProperties.isConfigured() || targetChatId == null || targetChatId.isBlank()) {
            throw new AppException(ErrorCode.OPERATION_FAILED,
                    "Tài khoản Admin chưa liên kết Telegram Chat ID hoặc hệ thống chưa cấu hình Telegram Bot");
        }

        LocalDateTime now = LocalDateTime.now();
        for (OtpSession existing : otpSessions.values()) {
            if (existing.getUserId().equals(user.getUserId())
                    && now.isBefore(existing.getExpiresAt())
                    && existing.getCreatedAt().plusSeconds(RESEND_COOLDOWN_SECONDS).isAfter(now)) {
                throw new AppException(ErrorCode.OPERATION_FAILED,
                        "Vui lòng đợi ít nhất 60 giây trước khi yêu cầu mã OTP mới");
            }
        }

        // Hủy các phiên OTP cũ của cùng user nếu có
        otpSessions.entrySet().removeIf(e -> e.getValue().getUserId().equals(user.getUserId()));

        String resetId = UUID.randomUUID().toString();
        String otpCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        OtpSession session = new OtpSession(
                resetId,
                user.getUserId(),
                user.getUsername(),
                targetChatId,
                otpCode,
                now,
                now.plusMinutes(OTP_EXPIRY_MINUTES),
                0
        );
        otpSessions.put(resetId, session);

        String ip = clientInfoResolver.getClientIpAddress();
        String userAgent = clientInfoResolver.getClientUserAgent();
        String message = String.format(
                "🔐 <b>[KÝ TÚC XÁ] KHÔI PHỤC MẬT KHẨU ADMIN</b>\n\n" +
                "👤 Tài khoản: <b>%s</b>\n" +
                "🔑 Mã OTP xác nhận: <code>%s</code>\n" +
                "⏳ Hiệu lực: <b>%d phút</b> (đến %s)\n" +
                "🌐 IP yêu cầu: <code>%s</code>\n" +
                "🖥️ Thiết bị: <i>%s</i>\n\n" +
                "⚠️ Nếu không phải bạn thực hiện, vui lòng bỏ qua tin nhắn này.",
                TelegramService.escapeHtml(user.getUsername()),
                otpCode,
                OTP_EXPIRY_MINUTES,
                session.getExpiresAt().format(TIME_FORMATTER),
                TelegramService.escapeHtml(ip),
                TelegramService.escapeHtml(userAgent)
        );
        telegramService.sendMessage(targetChatId, message);
        log.info("[ADMIN FORGOT PASSWORD] Đã gửi OTP khôi phục mật khẩu cho '{}' tới Telegram Chat ID={}",
                user.getUsername(), maskChatId(targetChatId));

        return Map.of(
                "resetId", resetId,
                "maskedChatId", maskChatId(targetChatId),
                "expiresInSeconds", OTP_EXPIRY_MINUTES * 60,
                "message", "Đã gửi mã OTP 6 số tới Telegram của Quản trị viên"
        );
    }

    /**
     * Bước 2: Xác thực OTP, đặt lại mật khẩu mới và mở khóa tài khoản nếu đang LOCKED.
     */
    @Transactional
    public String resetPasswordWithOtp(String resetId, String otpCode, String newPassword, String confirmPassword) {
        if (resetId == null || resetId.isBlank()) {
            throw new AppException(ErrorCode.OPERATION_FAILED, "Mã phiên khôi phục không được để trống");
        }
        if (otpCode == null || otpCode.isBlank()) {
            throw new AppException(ErrorCode.OPERATION_FAILED, "Mã OTP không được để trống");
        }
        if (newPassword == null || newPassword.isBlank()) {
            throw new AppException(ErrorCode.PASSWORD_BLANK);
        }
        if (newPassword.length() < 6) {
            throw new AppException(ErrorCode.PASSWORD_INVALID);
        }
        if (confirmPassword != null && !newPassword.equals(confirmPassword)) {
            throw new AppException(ErrorCode.OPERATION_FAILED, "Mật khẩu xác nhận không khớp");
        }

        OtpSession session = otpSessions.get(resetId.trim());
        if (session == null) {
            throw new AppException(ErrorCode.OPERATION_FAILED,
                    "Phiên khôi phục mật khẩu không tồn tại hoặc đã hết hạn");
        }

        synchronized (session) {
            // Kiểm tra lại trong map đề phòng thread khác đã xóa phiên
            if (!otpSessions.containsKey(session.getResetId())) {
                throw new AppException(ErrorCode.OPERATION_FAILED,
                        "Phiên khôi phục mật khẩu đã được sử dụng hoặc đã bị hủy");
            }

            if (LocalDateTime.now().isAfter(session.getExpiresAt())) {
                otpSessions.remove(session.getResetId());
                throw new AppException(ErrorCode.OPERATION_FAILED, "Mã OTP đã hết hạn (quá 5 phút)");
            }

            boolean matched = MessageDigest.isEqual(
                    session.getOtpCode().getBytes(StandardCharsets.UTF_8),
                    otpCode.trim().getBytes(StandardCharsets.UTF_8)
            );
            if (!matched) {
                int attempts = session.getFailedAttempts() + 1;
                session.setFailedAttempts(attempts);
                if (attempts >= MAX_OTP_ATTEMPTS) {
                    otpSessions.remove(session.getResetId());
                    throw new AppException(ErrorCode.OPERATION_FAILED,
                            "Bạn đã nhập sai mã OTP quá 5 lần. Phiên khôi phục đã bị hủy");
                }
                int remaining = MAX_OTP_ATTEMPTS - attempts;
                throw new AppException(ErrorCode.OPERATION_FAILED,
                        "Mã OTP không chính xác. Bạn còn " + remaining + " lần thử");
            }

            otpSessions.remove(session.getResetId());

            User user = userRepository.findById(session.getUserId())
                    .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_EXISTED));

            user.setPasswordHash(passwordEncoder.encode(newPassword));
            user.setFailedLoginAttempts(0);
            if ("LOCKED".equalsIgnoreCase(user.getStatus())) {
                user.setStatus("ACTIVE");
            }
            userRepository.save(user);

            if (refreshTokenService != null) {
                refreshTokenService.revokeAllActiveByUserId(user.getUserId());
            }
            if (auditLogService != null) {
                auditLogService.recordAction(
                        "ADMIN_RESET_PASSWORD_TELEGRAM",
                        "nguoiDung",
                        user.getUserId(),
                        null,
                        "Admin đặt lại mật khẩu & mở khóa qua Telegram OTP"
                );
            }

            telegramService.sendMessage(
                    session.getTelegramChatId(),
                    String.format("✅ <b>[KÝ TÚC XÁ]</b> Mật khẩu tài khoản Admin <b>%s</b> đã được đặt lại thành công lúc %s.",
                            TelegramService.escapeHtml(user.getUsername()),
                            LocalDateTime.now().format(TIME_FORMATTER))
            );
            log.info("[ADMIN FORGOT PASSWORD] Đặt lại mật khẩu thành công cho Admin '{}'", user.getUsername());
            return "Đặt lại mật khẩu và mở khóa tài khoản Admin thành công";
        }
    }

    @Scheduled(fixedRate = 600000)
    public void cleanupExpiredOtpSessions() {
        LocalDateTime now = LocalDateTime.now();
        otpSessions.entrySet().removeIf(entry -> entry.getValue().getExpiresAt().isBefore(now));
    }

    private String maskChatId(String chatId) {
        if (chatId == null || chatId.length() <= 4) {
            return "****";
        }
        return "****" + chatId.substring(chatId.length() - 4);
    }
}
