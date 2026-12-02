package org.javaup.exception;

/**
 * 认证依赖的 Redis 等基础设施不可用时抛出。
 */
public class AuthenticationServiceUnavailableException extends RuntimeException {

    public AuthenticationServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public AuthenticationServiceUnavailableException(String message) {
        super(message);
    }
}
