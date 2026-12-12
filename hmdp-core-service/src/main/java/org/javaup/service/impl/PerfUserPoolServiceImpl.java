package org.javaup.service.impl;

import cn.hutool.core.lang.UUID;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.javaup.dto.PerfUserPoolResult;
import org.javaup.dto.Result;
import org.javaup.entity.User;
import org.javaup.entity.UserInfo;
import org.javaup.entity.UserPhone;
import org.javaup.service.IPerfUserPoolService;
import org.javaup.service.IUserInfoService;
import org.javaup.service.IUserPhoneService;
import org.javaup.service.IUserRegistrationService;
import org.javaup.service.IUserService;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.javaup.utils.RedisConstants.LOGIN_USER_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_USER_TTL;

@Slf4j
@Service
@Profile("perf")
public class PerfUserPoolServiceImpl implements IPerfUserPoolService {

    private static final int MAX_COUNT = 100_000;
    private static final int MAX_SEQUENCE = 9_999_999;
    private static final int REDIS_BATCH_SIZE = 500;
    private static final long TOKEN_TTL_SECONDS =
            TimeUnit.SECONDS.convert(LOGIN_USER_TTL, TimeUnit.MINUTES);

    private final AtomicBoolean running = new AtomicBoolean(false);

    @Resource
    private IUserRegistrationService userRegistrationService;

    @Resource
    private IUserPhoneService userPhoneService;

    @Resource
    private IUserService userService;

    @Resource
    private IUserInfoService userInfoService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public PerfUserPoolResult prepare(int count,
                                      int startIndex,
                                      String phonePrefix,
                                      int level,
                                      String outputFile) {
        validate(count, startIndex, phonePrefix, level, outputFile);
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("用户池准备任务正在运行");
        }
        try {
            Path outputPath = Path.of(outputFile).toAbsolutePath().normalize();
            Path parent = outputPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            int created = 0;
            int reused = 0;
            int exported = 0;
            List<PerfUser> pendingSessions = new ArrayList<>(REDIS_BATCH_SIZE);

            try (BufferedWriter writer = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8)) {
                writer.write("userId,phone,loginToken,level");
                writer.newLine();

                for (int offset = 0; offset < count; offset++) {
                    int sequence = startIndex + offset;
                    String phone = phonePrefix + String.format("%07d", sequence);
                    User user = findByPhone(phone);
                    if (user == null) {
                        user = userRegistrationService.createUserWithPhone(phone);
                        created++;
                    } else {
                        reused++;
                    }

                    ensureLevel(user.getId(), level);
                    String token = UUID.randomUUID().toString(true);
                    PerfUser perfUser = new PerfUser(user.getId(), phone, token, level);
                    pendingSessions.add(perfUser);

                    writer.write(user.getId() + "," + phone + "," + token + "," + level);
                    writer.newLine();
                    exported++;

                    if (pendingSessions.size() >= REDIS_BATCH_SIZE) {
                        writeLoginSessions(pendingSessions);
                        pendingSessions.clear();
                    }
                }
            }

            if (!pendingSessions.isEmpty()) {
                writeLoginSessions(pendingSessions);
            }

            PerfUserPoolResult result = new PerfUserPoolResult(
                    count,
                    created,
                    reused,
                    exported,
                    outputPath.toString(),
                    TOKEN_TTL_SECONDS
            );
            log.info("性能测试用户池准备完成: requested={}, created={}, reused={}, output={}, ttlSeconds={}",
                    count, created, reused, outputPath, TOKEN_TTL_SECONDS);
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("写入用户池文件失败: " + outputFile, e);
        } finally {
            running.set(false);
        }
    }

    private User findByPhone(String phone) {
        UserPhone userPhone = userPhoneService.lambdaQuery()
                .eq(UserPhone::getPhone, phone)
                .one();
        if (userPhone == null) {
            return null;
        }
        User user = userService.getById(userPhone.getUserId());
        if (user == null) {
            throw new IllegalStateException("手机号已存在但用户不存在: " + phone);
        }
        return user;
    }

    private void ensureLevel(Long userId, int level) {
        UserInfo userInfo = userInfoService.lambdaQuery()
                .eq(UserInfo::getUserId, userId)
                .one();
        if (userInfo == null) {
            throw new IllegalStateException("用户信息不存在: userId=" + userId);
        }
        if (!Objects.equals(userInfo.getLevel(), level)) {
            Result<Void> result = userInfoService.updateUserLevel(userId, level);
            if (!Boolean.TRUE.equals(result.getSuccess())) {
                throw new IllegalStateException("更新用户等级失败: userId=" + userId
                        + ", error=" + result.getErrorMsg());
            }
        }
    }

    private void writeLoginSessions(List<PerfUser> perfUsers) {
        stringRedisTemplate.executePipelined(new SessionCallback<>() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public <K, V> Object execute(RedisOperations<K, V> operations) {
                RedisOperations<String, String> redisOperations = (RedisOperations) operations;
                for (PerfUser perfUser : perfUsers) {
                    String key = LOGIN_USER_KEY + perfUser.token();
                    Map<String, String> values = new LinkedHashMap<>();
                    values.put("id", perfUser.userId().toString());
                    values.put("nickName", "perf_user_" + perfUser.userId());
                    values.put("icon", "");
                    redisOperations.opsForHash().putAll(key, values);
                    redisOperations.expire(key, TOKEN_TTL_SECONDS, TimeUnit.SECONDS);
                }
                return null;
            }
        });
    }

    private void validate(int count,
                          int startIndex,
                          String phonePrefix,
                          int level,
                          String outputFile) {
        if (count <= 0 || count > MAX_COUNT) {
            throw new IllegalArgumentException("count 必须在 1~" + MAX_COUNT + " 之间");
        }
        if (startIndex <= 0 || startIndex + (long) count - 1 > MAX_SEQUENCE) {
            throw new IllegalArgumentException("startIndex 范围非法");
        }
        if (phonePrefix == null || !phonePrefix.matches("\\d{4}")) {
            throw new IllegalArgumentException("phonePrefix 必须是 4 位数字");
        }
        if (level < 1 || level > 9) {
            throw new IllegalArgumentException("level 必须在 1~9 之间");
        }
        if (outputFile == null || outputFile.isBlank()) {
            throw new IllegalArgumentException("outputFile 不能为空");
        }
    }

    private record PerfUser(Long userId, String phone, String token, int level) {
    }
}
