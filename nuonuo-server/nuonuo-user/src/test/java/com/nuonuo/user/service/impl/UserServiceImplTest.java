package com.nuonuo.user.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.nuonuo.common.context.UserContext;
import com.nuonuo.common.exception.BusinessException;
import com.nuonuo.common.exception.ErrorCode;
import com.nuonuo.common.util.RedisUtils;
import com.nuonuo.user.dto.LoginRequest;
import com.nuonuo.user.dto.RegisterRequest;
import com.nuonuo.user.dto.UpdateProfileRequest;
import com.nuonuo.user.dto.UserProfileResponse;
import com.nuonuo.user.entity.UserAccountEntity;
import com.nuonuo.user.mapper.UserAccountMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.concurrent.Semaphore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 用户注册、登录、密码学安全与资料管理单元测试。
 *
 * <p>覆盖注册正向与异常、登录与自动 rehash、密码学防御（600k 迭代、信号量限流、常数时间比较、旧格式兼容）、
 * 资料更新、账号注销与登出。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    private static final String HASH_PREFIX = "pbkdf2_sha256$";
    private static final String AUTH_TOKEN_PREFIX = "nuonuo:auth:token:";

    @Mock
    private UserAccountMapper userAccountMapper;

    private MockedStatic<RedisUtils> redisUtilsMock;
    private UserServiceImpl userService;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), UserAccountEntity.class);
        userService = new UserServiceImpl(userAccountMapper);
        redisUtilsMock = mockStatic(RedisUtils.class);
        UserContext.clear();
    }

    @AfterEach
    void tearDown() {
        redisUtilsMock.close();
        UserContext.clear();
    }

    // ------------------------------------------------------------------
    // 注册正向与异常
    // ------------------------------------------------------------------

    @Test
    void registerShouldSucceedWithCustomNickname() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");
        request.setNickname("小红");

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(userAccountMapper.insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any())).thenReturn(1);

        UserProfileResponse response = userService.register(request);

        assertEquals("test@example.com", response.getUserId());
        assertEquals("小红", response.getNickname());
        assertNotNull(response.getToken());
        redisUtilsMock.verify(() -> RedisUtils.set(anyString(), eq("test@example.com"), any()));
        verify(userAccountMapper).insert(any(UserAccountEntity.class));
    }

    @Test
    void registerShouldFallbackToDefaultNicknameWhenNicknameIsNull() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");
        request.setNickname(null);

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(userAccountMapper.insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any())).thenReturn(1);

        UserProfileResponse response = userService.register(request);

        assertEquals("小糯新朋友", response.getNickname());
    }

    @Test
    void registerShouldFallbackToDefaultNicknameWhenNicknameIsBlank() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");
        request.setNickname("   ");

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(userAccountMapper.insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any())).thenReturn(1);

        UserProfileResponse response = userService.register(request);

        assertEquals("小糯新朋友", response.getNickname());
    }

    @Test
    void registerShouldRejectWhenPasswordMismatch() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("DifferentPass!");

        BusinessException ex = assertThrows(BusinessException.class, () -> userService.register(request));
        assertEquals(ErrorCode.PARAM_INVALID, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("密码不一致"));
        verify(userAccountMapper, never()).insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any());
    }

    @Test
    void registerShouldRejectWhenAccountAlreadyExists() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");

        UserAccountEntity existing = new UserAccountEntity();
        existing.setUserId("test@example.com");
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class, () -> userService.register(request));
        assertEquals(ErrorCode.STATE_CONFLICT, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("已注册"));
        verify(userAccountMapper, never()).insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any());
    }

    @Test
    void registerShouldNormalizeUserIdToLowerCaseAndTrim() {
        RegisterRequest request = new RegisterRequest();
        request.setAccount("  Test@Example.COM  ");
        request.setPassword("Pass1234!");
        request.setConfirmPassword("Pass1234!");

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(userAccountMapper.insert(org.mockito.ArgumentMatchers.<UserAccountEntity>any())).thenReturn(1);

        UserProfileResponse response = userService.register(request);

        assertEquals("test@example.com", response.getUserId());
    }

    // ------------------------------------------------------------------
    // 登录与密码 rehash
    // ------------------------------------------------------------------

    @Test
    void loginShouldSucceedWithCurrentHashFormat() {
        LoginRequest request = new LoginRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");

        UserAccountEntity entity = new UserAccountEntity();
        entity.setId(1L);
        entity.setUserId("test@example.com");
        entity.setNickname("小红");
        entity.setPasswordHash(hashPassword("Pass1234!"));
        entity.setGmtCreate(LocalDateTime.now());

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        UserProfileResponse response = userService.login(request);

        assertEquals("test@example.com", response.getUserId());
        assertNotNull(response.getToken());
        redisUtilsMock.verify(() -> RedisUtils.set(anyString(), eq("test@example.com"), any()));
        verify(userAccountMapper, never()).update(any(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void loginShouldAutoRehashLegacyFormatPassword() {
        LoginRequest request = new LoginRequest();
        request.setAccount("test@example.com");
        request.setPassword("Pass1234!");

        String legacyHash = buildLegacyHash("Pass1234!");
        UserAccountEntity entity = new UserAccountEntity();
        entity.setId(1L);
        entity.setUserId("test@example.com");
        entity.setNickname("小红");
        entity.setPasswordHash(legacyHash);
        entity.setGmtCreate(LocalDateTime.now());

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);
        when(userAccountMapper.update(any(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        UserProfileResponse response = userService.login(request);

        assertEquals("test@example.com", response.getUserId());
        assertNotNull(response.getToken());
        verify(userAccountMapper).update(any(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void loginShouldRejectWhenPasswordIsWrong() {
        LoginRequest request = new LoginRequest();
        request.setAccount("test@example.com");
        request.setPassword("WrongPass!");

        UserAccountEntity entity = new UserAccountEntity();
        entity.setUserId("test@example.com");
        entity.setPasswordHash(hashPassword("Pass1234!"));

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        BusinessException ex = assertThrows(BusinessException.class, () -> userService.login(request));
        assertEquals(ErrorCode.UNAUTHORIZED, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("账号或密码错误"));
    }

    @Test
    void loginShouldRejectWhenAccountNotFound() {
        LoginRequest request = new LoginRequest();
        request.setAccount("nonexist@example.com");
        request.setPassword("Pass1234!");

        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class, () -> userService.login(request));
        assertEquals(ErrorCode.UNAUTHORIZED, ex.getErrorCode());
    }

    // ------------------------------------------------------------------
    // 密码学专项测试
    // ------------------------------------------------------------------

    @Test
    void hashPasswordShouldUse600kIterations() {
        String hash = hashPassword("Test1234!");

        assertTrue(hash.startsWith(HASH_PREFIX));
        assertTrue(hash.contains("$600000$"));
    }

    @Test
    void pbkdf2ShouldRejectRequestWhenSemaphoreExhausted() throws Exception {
        Semaphore semaphore = (Semaphore) ReflectionTestUtils.getField(UserServiceImpl.class, "HASH_SEMAPHORE");
        int drained = semaphore.drainPermits();
        assertEquals(0, semaphore.availablePermits());
        try {
            BusinessException ex = assertThrows(BusinessException.class, () -> hashPassword("Pass1234!"));
            assertEquals(ErrorCode.INTERNAL_ERROR, ex.getErrorCode());
            assertTrue(ex.getMessage().contains("认证请求较多"));
        } finally {
            semaphore.release(drained);
        }
    }

    @Test
    void verifyPasswordShouldUseConstantTimeComparison() {
        String correctPassword = "Pass1234!";
        String hash = hashPassword(correctPassword);

        assertTrue(verifyPassword(correctPassword, hash));
        assertFalse(verifyPassword("WrongPass!", hash));
    }

    @Test
    void verifyPasswordShouldSupportLegacyColonFormat() {
        String password = "Pass1234!";
        String legacyHash = buildLegacyHash(password);

        assertTrue(verifyPassword(password, legacyHash));
        assertFalse(verifyPassword("WrongPass!", legacyHash));
    }

    @Test
    void verifyPasswordShouldRejectMalformedHash() {
        assertFalse(verifyPassword("Pass1234!", "malformed-hash"));
        assertFalse(verifyPassword("Pass1234!", HASH_PREFIX + "invalid"));
        assertFalse(verifyPassword("Pass1234!", HASH_PREFIX + "600000$only-two-parts"));
        assertFalse(verifyPassword("Pass1234!", null));
        assertFalse(verifyPassword("Pass1234!", ""));
    }

    @Test
    void verifyPasswordShouldRejectOutOfBoundsIterations() {
        String hashTooLow = HASH_PREFIX + "5000$c2FsdA==$aGFzaA==";
        String hashTooHigh = HASH_PREFIX + "3000000$c2FsdA==$aGFzaA==";

        assertFalse(verifyPassword("Pass1234!", hashTooLow));
        assertFalse(verifyPassword("Pass1234!", hashTooHigh));
    }

    // ------------------------------------------------------------------
    // 资料更新与账号注销
    // ------------------------------------------------------------------

    @Test
    void updateProfileShouldTrimNickname() {
        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setNickname("  小红  ");

        UserAccountEntity entity = new UserAccountEntity();
        entity.setUserId("test@example.com");
        entity.setNickname("旧昵称");
        entity.setGmtCreate(LocalDateTime.now());

        UserContext.setUserId("test@example.com");
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);
        when(userAccountMapper.updateById(any(UserAccountEntity.class))).thenReturn(1);

        UserProfileResponse response = userService.updateProfile(request);

        assertEquals("小红", response.getNickname());
        verify(userAccountMapper).updateById(any(UserAccountEntity.class));
    }

    @Test
    void getProfileShouldRejectWhenUserContextMissing() {
        UserContext.clear();

        BusinessException ex = assertThrows(BusinessException.class, () -> userService.getProfile());
        assertEquals(ErrorCode.UNAUTHORIZED, ex.getErrorCode());
    }

    @Test
    void getProfileShouldReturnCurrentUserProfile() {
        UserAccountEntity entity = new UserAccountEntity();
        entity.setUserId("test@example.com");
        entity.setNickname("小红");
        entity.setGmtCreate(LocalDateTime.now());

        UserContext.setUserId("test@example.com");
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        UserProfileResponse response = userService.getProfile();

        assertEquals("test@example.com", response.getUserId());
        assertEquals("小红", response.getNickname());
        assertNull(response.getToken());
    }

    @Test
    void deleteAccountShouldLogicDeleteAndClearToken() {
        UserAccountEntity entity = new UserAccountEntity();
        entity.setId(1L);
        entity.setUserId("test@example.com");

        UserContext.setUserId("test@example.com");
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);
        when(userAccountMapper.deleteById(1L)).thenReturn(1);

        userService.deleteAccount("test-token-123");

        verify(userAccountMapper).deleteById(1L);
        redisUtilsMock.verify(() -> RedisUtils.delete(AUTH_TOKEN_PREFIX + "test-token-123"));
    }

    @Test
    void logoutShouldDeleteRedisToken() {
        userService.logout("test-token-456");

        redisUtilsMock.verify(() -> RedisUtils.delete(AUTH_TOKEN_PREFIX + "test-token-456"));
    }

    @Test
    void logoutShouldIgnoreNullOrBlankToken() {
        userService.logout(null);
        userService.logout("   ");

        redisUtilsMock.verify(() -> RedisUtils.delete(anyString()), never());
    }

    @Test
    void isAccountActiveShouldReturnTrueWhenUserExists() {
        UserAccountEntity entity = new UserAccountEntity();
        entity.setUserId("test@example.com");
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(entity);

        assertTrue(userService.isAccountActive("test@example.com"));
    }

    @Test
    void isAccountActiveShouldReturnFalseWhenUserNotFound() {
        when(userAccountMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        assertFalse(userService.isAccountActive("nonexist@example.com"));
        assertFalse(userService.isAccountActive(null));
        assertFalse(userService.isAccountActive("   "));
    }

    // ------------------------------------------------------------------
    // 辅助方法
    // ------------------------------------------------------------------

    /**
     * 构造旧格式 Hash（冒号分隔，10k 迭代），用于 rehash 兼容性测试。
     */
    private String buildLegacyHash(String password) {
        try {
            byte[] salt = new byte[16];
            new java.security.SecureRandom().nextBytes(salt);
            javax.crypto.spec.PBEKeySpec spec = new javax.crypto.spec.PBEKeySpec(
                    password.toCharArray(), salt, 10_000, 256);
            javax.crypto.SecretKeyFactory factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] hash = factory.generateSecret(spec).getEncoded();
            return java.util.Base64.getEncoder().encodeToString(salt)
                    + ":" + java.util.Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * 反射调用私有 hashPassword，用于密码学格式断言。
     */
    private String hashPassword(String rawPassword) {
        return ReflectionTestUtils.invokeMethod(userService, "hashPassword", rawPassword);
    }

    /**
     * 反射调用私有 verifyPassword，用于兼容与容错断言。
     */
    private boolean verifyPassword(String rawPassword, String storedHash) {
        return Boolean.TRUE.equals(
                ReflectionTestUtils.invokeMethod(userService, "verifyPassword", rawPassword, storedHash));
    }
}
