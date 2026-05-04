package com.nuonuo.ingredient.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.common.context.UserContext;
import com.nuonuo.ingredient.dto.IngredientCheckRequest;
import com.nuonuo.ingredient.dto.IngredientCheckResponse;
import com.nuonuo.ingredient.service.IngredientCheckService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 成分配伍禁忌校验控制器单元测试。
 *
 * <p>使用 {@code MockMvcBuilders.standaloneSetup} 独立启动控制器，Service 层由 Mockito 提供桩实现。
 */
@ExtendWith(MockitoExtension.class)
class IngredientControllerTest {

    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private IngredientCheckService ingredientCheckService;

    private MockedStatic<UserContext> userContextMock;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new IngredientController(ingredientCheckService)).build();
        userContextMock = mockStatic(UserContext.class);
    }

    @AfterEach
    void tearDown() {
        userContextMock.close();
    }

    @Test
    void checkShouldReturn200WithConflictResult() throws Exception {
        userContextMock.when(UserContext::getUserId).thenReturn("u-test");

        IngredientCheckResponse response = new IngredientCheckResponse();
        response.setMatchedIngredients(List.of("水杨酸", "视黄醇"));
        IngredientCheckResponse.ConflictDetail detail = new IngredientCheckResponse.ConflictDetail();
        detail.setPair("水杨酸 + 视黄醇");
        detail.setConflictLevel("STRICT_FORBID");
        detail.setRuleLevel("SINGLE");
        response.setConflicts(List.of(detail));
        response.setRequiresConservativeGuard(false);

        when(ingredientCheckService.check(eq("u-test"), eq("s-001"), anyString()))
                .thenReturn(response);

        IngredientCheckRequest request = new IngredientCheckRequest();
        request.setText("水杨酸和视黄醇可以同时用吗");
        request.setSessionId("s-001");

        mockMvc.perform(post("/api/v1/ingredients/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.conflicts[0].conflictLevel").value("STRICT_FORBID"))
                .andExpect(jsonPath("$.data.matchedIngredients[0]").value("水杨酸"));

        verify(ingredientCheckService).check(eq("u-test"), eq("s-001"), eq("水杨酸和视黄醇可以同时用吗"));
    }

    @Test
    void checkShouldPassNullUserIdWhenContextEmpty() throws Exception {
        userContextMock.when(UserContext::getUserId).thenReturn(null);

        IngredientCheckResponse response = new IngredientCheckResponse();
        response.setMatchedIngredients(List.of("玻尿酸"));
        response.setConflicts(List.of());
        response.setRequiresConservativeGuard(false);

        when(ingredientCheckService.check(eq(null), eq(null), anyString()))
                .thenReturn(response);

        IngredientCheckRequest request = new IngredientCheckRequest();
        request.setText("玻尿酸精华可以单独使用吗");

        mockMvc.perform(post("/api/v1/ingredients/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.conflicts").isEmpty());

        verify(ingredientCheckService).check(eq(null), eq(null), eq("玻尿酸精华可以单独使用吗"));
    }
}
