package org.javaup.service.impl;

import org.javaup.exception.AuthenticationServiceUnavailableException;
import org.javaup.service.ILoginCodeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoginCodeServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @InjectMocks
    private LoginCodeServiceImpl loginCodeService;

    @ParameterizedTest
    @CsvSource({
            "1, SUCCESS",
            "0, PHONE_COOLDOWN",
            "-1, PHONE_LIMIT",
            "-2, IP_LIMIT"
    })
    void mapsSendCodeScriptResult(long scriptResult, ILoginCodeService.SendCodeResult expected) {
        when(stringRedisTemplate.execute(
                any(DefaultRedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(scriptResult);

        ILoginCodeService.SendCodeResult actual =
                loginCodeService.sendCode("13800138000", "127.0.0.1", "123456");

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    @SuppressWarnings("unchecked")
    void passesRateLimitAndCaptchaTtlArgumentsToScript() {
        when(stringRedisTemplate.execute(
                any(DefaultRedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(1L);

        loginCodeService.sendCode("13800138000", "127.0.0.1", "123456");

        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(stringRedisTemplate).execute(
                any(DefaultRedisScript.class), keysCaptor.capture(), argsCaptor.capture());

        assertThat(keysCaptor.getValue()).containsExactly(
                "login:code:cooldown:13800138000",
                "login:code:send:phone:13800138000",
                "login:code:send:ip:127.0.0.1",
                "login:code:13800138000",
                "login:code:attempt:13800138000");
        assertThat(argsCaptor.getValue()).containsExactly(
                "60", "5", "20", "3600", "123456", "120");
    }

    @ParameterizedTest
    @CsvSource({
            "1, SUCCESS",
            "0, INVALID",
            "-1, EXPIRED",
            "-2, TOO_MANY_ATTEMPTS"
    })
    void mapsVerifyCodeScriptResult(long scriptResult, ILoginCodeService.VerifyCodeResult expected) {
        when(stringRedisTemplate.execute(
                any(DefaultRedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(scriptResult);

        ILoginCodeService.VerifyCodeResult actual =
                loginCodeService.verifyCode("13800138000", "123456");

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void rejectsUnknownRedisScriptResult() {
        when(stringRedisTemplate.execute(
                any(DefaultRedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(99L);

        assertThatThrownBy(
                () -> loginCodeService.verifyCode("13800138000", "123456"))
                .isInstanceOf(AuthenticationServiceUnavailableException.class);
    }
}
