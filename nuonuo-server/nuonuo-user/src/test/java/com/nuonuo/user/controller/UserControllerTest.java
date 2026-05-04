package com.nuonuo.user.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.user.dto.LoginRequest;
import com.nuonuo.user.dto.RegisterRequest;
import com.nuonuo.user.dto.UpdateProfileRequest;
import com.nuonuo.user.dto.UserProfileResponse;
import com.nuonuo.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 用户控制器 REST 层单元测试。
 *
 * <p>使用 {@code MockMvcBuilders.standaloneSetup} 独立启动控制器，无需 Spring Boot 完整上下文，
 * Service 层由 Mockito 提供桩实现。
 */
@ExtendWith(MockitoExtension.class)
class UserControllerTest {

    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private UserService userService;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new UserController(userService)).build();
    }

    @Test
    void registerShouldReturn200WithToken() throws Exception {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");
        request.setNickname("小红");

        when(userService.register(any(RegisterRequest.class)))
                .thenReturn(buildProfile("test@example.com", "小红", "token-abc"));

        mockMvc.perform(post("/api/v1/user/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.userId").value("test@example.com"))
                .andExpect(jsonPath("$.data.nickname").value("小红"))
                .andExpect(jsonPath("$.data.token").value("token-abc"));
    }

    @Test
    void loginShouldReturn200WithToken() throws Exception {
        LoginRequest request = new LoginRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");

        when(userService.login(any(LoginRequest.class)))
                .thenReturn(buildProfile("test@example.com", "小红", "token-xyz"));

        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.token").value("token-xyz"));
    }

    @Test
    void getProfileShouldReturn200() throws Exception {
        when(userService.getProfile())
                .thenReturn(buildProfile("test@example.com", "小红", null));

        mockMvc.perform(get("/api/v1/user/profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.userId").value("test@example.com"))
                .andExpect(jsonPath("$.data.nickname").value("小红"));
    }

    @Test
    void updateProfileShouldReturn200WithUpdatedNickname() throws Exception {
        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setNickname("小明");

        when(userService.updateProfile(any(UpdateProfileRequest.class)))
                .thenReturn(buildProfile("test@example.com", "小明", null));

        mockMvc.perform(patch("/api/v1/user/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.nickname").value("小明"));
    }

    @Test
    void logoutShouldReturn200AndExtractBearerToken() throws Exception {
        mockMvc.perform(post("/api/v1/user/logout")
                        .header("Authorization", "Bearer token-logout-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"));

        verify(userService).logout(eq("token-logout-123"));
    }

    @Test
    void logoutShouldPassNullWhenAuthorizationHeaderMissing() throws Exception {
        mockMvc.perform(post("/api/v1/user/logout"))
                .andExpect(status().isOk());

        verify(userService).logout(eq(null));
    }

    @Test
    void deleteAccountShouldReturn200AndExtractBearerToken() throws Exception {
        mockMvc.perform(delete("/api/v1/user/account")
                        .header("Authorization", "Bearer token-delete-456"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"));

        verify(userService).deleteAccount(eq("token-delete-456"));
    }

    @Test
    void resolveBearerTokenShouldReturnNullWhenHeaderLacksPrefix() throws Exception {
        mockMvc.perform(post("/api/v1/user/logout")
                        .header("Authorization", "Basic dXNlcjpwYXNz"))
                .andExpect(status().isOk());

        verify(userService).logout(eq(null));
    }

    private UserProfileResponse buildProfile(String userId, String nickname, String token) {
        UserProfileResponse response = new UserProfileResponse();
        response.setUserId(userId);
        response.setNickname(nickname);
        response.setGmtCreate(LocalDateTime.now());
        response.setToken(token);
        return response;
    }
}
