package org.javaup.service.impl;

import jakarta.servlet.http.HttpSession;
import org.javaup.dto.LoginFormDTO;
import org.javaup.dto.Result;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class LoginTransactionBoundaryTest {

    @Test
    void loginOrchestratorMustNotHoldDatabaseTransaction() throws NoSuchMethodException {
        Transactional transactional = UserServiceImpl.class
                .getMethod("login", LoginFormDTO.class, HttpSession.class)
                .getAnnotation(Transactional.class);

        assertThat(transactional).isNull();
    }

    @Test
    void userCreationMustRunInDedicatedTransaction() throws NoSuchMethodException {
        Transactional transactional = UserRegistrationServiceImpl.class
                .getMethod("createUserWithPhone", String.class)
                .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
    }

    @Test
    void blankCaptchaFailsBeforeCallingRedisOrDatabase() {
        UserServiceImpl userService = new UserServiceImpl();
        LoginFormDTO loginForm = new LoginFormDTO();
        loginForm.setPhone("13800138000");
        loginForm.setCode(" ");

        Result<String> result = userService.login(loginForm, mock(HttpSession.class));

        assertThat(result.getSuccess()).isFalse();
        assertThat(result.getErrorMsg()).isEqualTo("验证码错误");
    }
}
