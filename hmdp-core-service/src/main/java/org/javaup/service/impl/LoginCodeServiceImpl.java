package org.javaup.service.impl;

import jakarta.annotation.Resource;
import org.javaup.exception.AuthenticationServiceUnavailableException;
import org.javaup.service.ILoginCodeService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

import static org.javaup.utils.RedisConstants.LOGIN_CODE_ATTEMPT_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_ATTEMPT_TTL_SECONDS;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_COOLDOWN_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_COOLDOWN_SECONDS;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_IP_LIMIT_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_MAX_ATTEMPTS;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_MAX_SEND_PER_HOUR;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_MAX_SEND_PER_IP_PER_HOUR;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_PHONE_LIMIT_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_SEND_WINDOW_SECONDS;
import static org.javaup.utils.RedisConstants.LOGIN_CODE_TTL;

/**
 * 登录验证码的发送限流、存储和一次性消费。
 */
@Service
public class LoginCodeServiceImpl implements ILoginCodeService {

    private static final DefaultRedisScript<Long> SEND_CODE_SCRIPT;
    private static final DefaultRedisScript<Long> VERIFY_CODE_SCRIPT;

    static {
        SEND_CODE_SCRIPT = new DefaultRedisScript<>();
        SEND_CODE_SCRIPT.setLocation(new ClassPathResource("lua/send_login_code.lua"));
        SEND_CODE_SCRIPT.setResultType(Long.class);

        VERIFY_CODE_SCRIPT = new DefaultRedisScript<>();
        VERIFY_CODE_SCRIPT.setLocation(new ClassPathResource("lua/verify_login_code.lua"));
        VERIFY_CODE_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public SendCodeResult sendCode(String phone, String clientIp, String code) {
        List<String> keys = List.of(
                LOGIN_CODE_COOLDOWN_KEY + phone,
                LOGIN_CODE_PHONE_LIMIT_KEY + phone,
                LOGIN_CODE_IP_LIMIT_KEY + clientIp,
                LOGIN_CODE_KEY + phone,
                LOGIN_CODE_ATTEMPT_KEY + phone
        );
        try {
            Long result = stringRedisTemplate.execute(
                    SEND_CODE_SCRIPT,
                    keys,
                    LOGIN_CODE_COOLDOWN_SECONDS.toString(),
                    LOGIN_CODE_MAX_SEND_PER_HOUR.toString(),
                    LOGIN_CODE_MAX_SEND_PER_IP_PER_HOUR.toString(),
                    LOGIN_CODE_SEND_WINDOW_SECONDS.toString(),
                    code,
                    String.valueOf(LOGIN_CODE_TTL * 60)
            );
            if (result == null) {
                throw unavailable();
            }
            return switch (result.intValue()) {
                case 1 -> SendCodeResult.SUCCESS;
                case 0 -> SendCodeResult.PHONE_COOLDOWN;
                case -1 -> SendCodeResult.PHONE_LIMIT;
                case -2 -> SendCodeResult.IP_LIMIT;
                default -> throw unavailable();
            };
        } catch (DataAccessException e) {
            throw new AuthenticationServiceUnavailableException("验证码服务暂不可用，请稍后重试", e);
        }
    }

    @Override
    public VerifyCodeResult verifyCode(String phone, String code) {
        List<String> keys = List.of(
                LOGIN_CODE_KEY + phone,
                LOGIN_CODE_ATTEMPT_KEY + phone
        );
        try {
            Long result = stringRedisTemplate.execute(
                    VERIFY_CODE_SCRIPT,
                    keys,
                    code,
                    LOGIN_CODE_MAX_ATTEMPTS.toString(),
                    LOGIN_CODE_ATTEMPT_TTL_SECONDS.toString()
            );
            if (result == null) {
                throw unavailable();
            }
            return switch (result.intValue()) {
                case 1 -> VerifyCodeResult.SUCCESS;
                case 0 -> VerifyCodeResult.INVALID;
                case -1 -> VerifyCodeResult.EXPIRED;
                case -2 -> VerifyCodeResult.TOO_MANY_ATTEMPTS;
                default -> throw unavailable();
            };
        } catch (DataAccessException e) {
            throw new AuthenticationServiceUnavailableException("验证码服务暂不可用，请稍后重试", e);
        }
    }

    private AuthenticationServiceUnavailableException unavailable() {
        return new AuthenticationServiceUnavailableException("验证码服务暂不可用，请稍后重试");
    }

}
