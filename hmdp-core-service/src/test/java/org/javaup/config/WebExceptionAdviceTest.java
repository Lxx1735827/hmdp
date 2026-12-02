package org.javaup.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.javaup.dto.Result;
import org.javaup.exception.AuthenticationServiceUnavailableException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebExceptionAdviceTest {

    @Test
    void mapsAuthenticationDependencyFailureToServiceUnavailable() {
        WebExceptionAdvice advice = new WebExceptionAdvice();
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getRequestURL())
                .thenReturn(new StringBuffer("http://localhost/user/login"));

        Result<String> result = advice.authenticationServiceUnavailableHandler(
                request,
                response,
                new AuthenticationServiceUnavailableException("登录服务暂不可用，请稍后重试"));

        verify(response).setStatus(503);
        assertThat(result.getSuccess()).isFalse();
        assertThat(result.getErrorMsg()).isEqualTo("登录服务暂不可用，请稍后重试");
    }
}
