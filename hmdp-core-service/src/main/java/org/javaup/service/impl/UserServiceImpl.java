package org.javaup.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.javaup.core.RedisKeyManage;
import org.javaup.dto.LoginFormDTO;
import org.javaup.dto.Result;
import org.javaup.dto.UserDTO;
import org.javaup.entity.User;
import org.javaup.entity.UserInfo;
import org.javaup.entity.UserPhone;
import org.javaup.exception.AuthenticationServiceUnavailableException;
import org.javaup.mapper.UserMapper;
import org.javaup.redis.RedisCache;
import org.javaup.redis.RedisKeyBuild;
import org.javaup.service.IUserInfoService;
import org.javaup.service.IUserPhoneService;
import org.javaup.service.IUserService;
import org.javaup.service.ILoginCodeService;
import org.javaup.service.ILoginCodeService.SendCodeResult;
import org.javaup.service.ILoginCodeService.VerifyCodeResult;
import org.javaup.service.IUserRegistrationService;
import org.javaup.utils.RegexUtils;
import org.javaup.utils.UserHolder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.connection.BitFieldSubCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.javaup.utils.RedisConstants.LOGIN_USER_KEY;
import static org.javaup.utils.RedisConstants.LOGIN_USER_TTL;
import static org.javaup.utils.RedisConstants.USER_SIGN_KEY;

/**
 * @program: 黑马点评-plus升级版实战项目。添加 阿星不是程序员 微信，添加时备注 点评 来获取项目的完整资料
 * @description: 用户 接口实现
 * @author: 阿星不是程序员
 **/
@Slf4j
@Service
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {

    private static final DefaultRedisScript<Long> SAVE_LOGIN_TOKEN_SCRIPT;

    static {
        SAVE_LOGIN_TOKEN_SCRIPT = new DefaultRedisScript<>();
        SAVE_LOGIN_TOKEN_SCRIPT.setLocation(new ClassPathResource("lua/save_login_token.lua"));
        SAVE_LOGIN_TOKEN_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    
    @Resource
    private IUserInfoService userInfoService;
    
    @Resource
    private IUserPhoneService userPhoneService;

    @Resource
    private RedisCache redisCache;

    @Resource
    private ILoginCodeService loginCodeService;

    @Resource
    private IUserRegistrationService userRegistrationService;

    @Override
    public Result<String> sendCode(String phone, String clientIp, HttpSession session) {
        // 1.校验手机号
        if (RegexUtils.isPhoneInvalid(phone)) {
            // 2.如果不符合，返回错误信息
            return Result.fail("手机号格式错误！");
        }
        // 3.符合，生成验证码
        String code = RandomUtil.randomNumbers(6);

        // 4.原子执行发送限流、保存验证码和重置错误次数
        SendCodeResult sendCodeResult = loginCodeService.sendCode(phone, clientIp, code);
        if (sendCodeResult == SendCodeResult.PHONE_COOLDOWN) {
            return Result.fail("验证码发送过于频繁，请60秒后重试");
        }
        if (sendCodeResult == SendCodeResult.PHONE_LIMIT) {
            return Result.fail("该手机号验证码发送次数已达上限，请稍后重试");
        }
        if (sendCodeResult == SendCodeResult.IP_LIMIT) {
            return Result.fail("当前网络验证码发送次数已达上限，请稍后重试");
        }

        // 5.发送验证码
        log.info("发送短信验证码成功，验证码：{}", code);
        // 返回ok
        return Result.ok(code);
    }

    @Override
    public Result<String> login(LoginFormDTO loginForm, HttpSession session) {
        // 1.校验手机号
        String phone = loginForm.getPhone();
        if (RegexUtils.isPhoneInvalid(phone)) {
            // 2.如果不符合，返回错误信息
            return Result.fail("手机号格式错误！");
        }
        if (StrUtil.isBlank(loginForm.getCode())) {
            return Result.fail("验证码错误");
        }
        // 3.使用 Lua 原子校验并消费验证码
        VerifyCodeResult verifyCodeResult = loginCodeService.verifyCode(phone, loginForm.getCode());
        if (verifyCodeResult == VerifyCodeResult.INVALID) {
            return Result.fail("验证码错误");
        }
        if (verifyCodeResult == VerifyCodeResult.EXPIRED) {
            return Result.fail("验证码不存在或已过期");
        }
        if (verifyCodeResult == VerifyCodeResult.TOO_MANY_ATTEMPTS) {
            return Result.fail("验证码错误次数过多，请重新获取");
        }

        // 4.根据手机号查询用户
        User user = findUserByPhone(phone);
        // 5.判断用户是否存在
        if (user == null) {
            try {
                // 独立事务提交完成后，方法才会返回
                user = userRegistrationService.createUserWithPhone(phone);
            } catch (DuplicateKeyException exception) {
                // 并发创建时以数据库中已提交的用户为准
                user = findUserByPhone(phone);
                if (user == null) {
                    throw exception;
                }
            }
        }

        // 7.保存用户信息到 redis中
        // 7.1.随机生成token，作为登录令牌
        String token = cn.hutool.core.lang.UUID.randomUUID().toString(true);
        // 7.2.将User对象转为HashMap存储
        UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
        Map<String, Object> userMap = BeanUtil.beanToMap(userDTO, new HashMap<>(),
                CopyOptions.create()
                        .setIgnoreNullValue(true)
                        .setFieldValueEditor((fieldName, fieldValue) -> fieldValue.toString()));
        // 7.3.存储
        String tokenKey = LOGIN_USER_KEY + token;
        saveLoginToken(tokenKey, userMap);

        // 8.返回token
        try {
            maintainLevelSetMembership(user.getId());
        } catch (Exception e) {
            // 忽略异常，避免影响登录
        }
        return Result.ok(token);
    }

    @Override
    public Result<Void> sign() {
        // 1.获取当前登录用户
        Long userId = UserHolder.getUser().getId();
        // 2.获取日期
        LocalDateTime now = LocalDateTime.now();
        // 3.拼接key
        String keySuffix = now.format(DateTimeFormatter.ofPattern(":yyyyMM"));
        String key = USER_SIGN_KEY + userId + keySuffix;
        // 4.获取今天是本月的第几天
        int dayOfMonth = now.getDayOfMonth();
        // 5.写入Redis SETBIT key offset 1
        stringRedisTemplate.opsForValue().setBit(key, dayOfMonth - 1, true);
        return Result.ok();
    }

    @Override
    public Result<Integer> signCount() {
        // 1.获取当前登录用户
        Long userId = UserHolder.getUser().getId();
        // 2.获取日期
        LocalDateTime now = LocalDateTime.now();
        // 3.拼接key
        String keySuffix = now.format(DateTimeFormatter.ofPattern(":yyyyMM"));
        String key = USER_SIGN_KEY + userId + keySuffix;
        // 4.获取今天是本月的第几天
        int dayOfMonth = now.getDayOfMonth();
        // 5.获取本月截止今天为止的所有的签到记录，返回的是一个十进制的数字 BITFIELD sign:5:202203 GET u14 0
        List<Long> result = stringRedisTemplate.opsForValue().bitField(
                key,
                BitFieldSubCommands.create()
                        .get(BitFieldSubCommands.BitFieldType.unsigned(dayOfMonth)).valueAt(0)
        );
        if (result == null || result.isEmpty()) {
            // 没有任何签到结果
            return Result.ok(0);
        }
        Long num = result.get(0);
        if (num == null || num == 0) {
            return Result.ok(0);
        }
        // 6.循环遍历
        int count = 0;
        while (true) {
            // 6.1.让这个数字与1做与运算，得到数字的最后一个bit位  // 判断这个bit位是否为0
            if ((num & 1) == 0) {
                // 如果为0，说明未签到，结束
                break;
            }else {
                // 如果不为0，说明已签到，计数器+1
                count++;
            }
            // 把数字右移一位，抛弃最后一个bit位，继续下一个bit位
            num >>>= 1;
        }
        return Result.ok(count);
    }
    
    private User findUserByPhone(String phone) {
        UserPhone userPhone = userPhoneService.lambdaQuery().eq(UserPhone::getPhone, phone).one();
        if (userPhone == null) {
            return null;
        }
        return getById(userPhone.getUserId());
    }

    private void saveLoginToken(String tokenKey, Map<String, Object> userMap) {
        String[] args = new String[userMap.size() * 2 + 1];
        args[0] = String.valueOf(TimeUnit.SECONDS.convert(LOGIN_USER_TTL, TimeUnit.MINUTES));
        int index = 1;
        for (Map.Entry<String, Object> entry : userMap.entrySet()) {
            args[index++] = entry.getKey();
            args[index++] = String.valueOf(entry.getValue());
        }
        try {
            Long result = stringRedisTemplate.execute(
                    SAVE_LOGIN_TOKEN_SCRIPT,
                    Collections.singletonList(tokenKey),
                    args
            );
            if (result == null || result != 1L) {
                throw new AuthenticationServiceUnavailableException("登录服务暂不可用，请稍后重试");
            }
        } catch (DataAccessException exception) {
            throw new AuthenticationServiceUnavailableException("登录服务暂不可用，请稍后重试", exception);
        }
    }
    
    private void maintainLevelSetMembership(Long userId) {
        if (userId == null) {
            return;
        }
        UserInfo info = userInfoService.lambdaQuery().eq(UserInfo::getUserId, userId).one();
        if (info == null || info.getLevel() == null || info.getLevel() <= 0) {
            return;
        }
        Integer level = info.getLevel();
        redisCache.addForSet(
                RedisKeyBuild.createRedisKey(RedisKeyManage.SECKILL_USER_LEVEL_MEMBERS_TAG_KEY, level),
                userId
        );
    }
}
