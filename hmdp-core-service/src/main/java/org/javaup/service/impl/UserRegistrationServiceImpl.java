package org.javaup.service.impl;

import cn.hutool.core.util.RandomUtil;
import jakarta.annotation.Resource;
import org.javaup.entity.User;
import org.javaup.entity.UserInfo;
import org.javaup.entity.UserPhone;
import org.javaup.mapper.UserMapper;
import org.javaup.service.IUserInfoService;
import org.javaup.service.IUserPhoneService;
import org.javaup.service.IUserRegistrationService;
import org.javaup.toolkit.SnowflakeIdGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static org.javaup.utils.SystemConstants.USER_NICK_NAME_PREFIX;

/**
 * 用户注册事务边界。方法返回时，数据库事务已经提交。
 */
@Service
public class UserRegistrationServiceImpl implements IUserRegistrationService {

    @Resource
    private UserMapper userMapper;

    @Resource
    private IUserInfoService userInfoService;

    @Resource
    private IUserPhoneService userPhoneService;

    @Resource
    private SnowflakeIdGenerator snowflakeIdGenerator;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public User createUserWithPhone(String phone) {
        User user = new User();
        user.setId(snowflakeIdGenerator.nextId());
        user.setPhone(phone);
        user.setNickName(USER_NICK_NAME_PREFIX + RandomUtil.randomString(10));
        userMapper.insert(user);

        UserInfo userInfo = new UserInfo();
        userInfo.setId(snowflakeIdGenerator.nextId());
        userInfo.setUserId(user.getId());
        userInfo.setLevel(1);
        userInfoService.save(userInfo);

        UserPhone userPhone = new UserPhone();
        userPhone.setId(snowflakeIdGenerator.nextId());
        userPhone.setUserId(user.getId());
        userPhone.setPhone(phone);
        userPhoneService.save(userPhone);
        return user;
    }
}
