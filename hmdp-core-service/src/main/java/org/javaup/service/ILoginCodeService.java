package org.javaup.service;

/**
 * 登录验证码服务。
 */
public interface ILoginCodeService {

    SendCodeResult sendCode(String phone, String clientIp, String code);

    VerifyCodeResult verifyCode(String phone, String code);

    enum SendCodeResult {
        SUCCESS,
        PHONE_COOLDOWN,
        PHONE_LIMIT,
        IP_LIMIT
    }

    enum VerifyCodeResult {
        SUCCESS,
        INVALID,
        EXPIRED,
        TOO_MANY_ATTEMPTS
    }
}
