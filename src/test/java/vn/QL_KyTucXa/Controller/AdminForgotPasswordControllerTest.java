package vn.QL_KyTucXa.Controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import vn.QL_KyTucXa.Exception.GlobalExceptionHandler;
import vn.QL_KyTucXa.Service.AdminForgotPasswordService;

import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminForgotPasswordControllerTest {

    @Mock
    AdminForgotPasswordService adminForgotPasswordService;

    @InjectMocks
    AdminForgotPasswordController controller;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("POST /api/auth/admin-forgot-password/request-otp - Trả 200 OK và resetId")
    void requestOtp_returns200() throws Exception {
        when(adminForgotPasswordService.requestOtp("admin"))
                .thenReturn(Map.of("resetId", "res-1", "maskedChatId", "****7548"));

        mockMvc.perform(post("/api/auth/admin-forgot-password/request-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(100))
                .andExpect(jsonPath("$.result.resetId").value("res-1"));
    }

    @Test
    @DisplayName("POST /api/auth/admin-forgot-password/reset - Trả 200 OK khi đặt lại mật khẩu thành công")
    void resetPassword_returns200() throws Exception {
        when(adminForgotPasswordService.resetPasswordWithOtp("res-1", "123456", "newPass123", "newPass123"))
                .thenReturn("Đặt lại mật khẩu và mở khóa tài khoản Admin thành công");

        mockMvc.perform(post("/api/auth/admin-forgot-password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resetId", "res-1",
                                "otpCode", "123456",
                                "newPassword", "newPass123",
                                "confirmPassword", "newPass123"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(100));
    }
}
