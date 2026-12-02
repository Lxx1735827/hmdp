package org.javaup.service;

import org.javaup.entity.User;

/**
 * 用户注册服务。
 */
public interface IUserRegistrationService {

    User createUserWithPhone(String phone);
}
