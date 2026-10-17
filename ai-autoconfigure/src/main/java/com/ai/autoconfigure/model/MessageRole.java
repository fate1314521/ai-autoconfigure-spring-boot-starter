package com.ai.autoconfigure.model;

/**
 * 消息角色枚举
 * <p>区分 user / system / assistant 三种角色</p>
 *
 * @author ai-autoconfigure
 */
public enum MessageRole {

    /** 用户消息 */
    USER("user"),

    /** 系统指令消息 */
    SYSTEM("system"),

    /** 助手（AI）消息 */
    ASSISTANT("assistant");

    private final String value;

    MessageRole(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    /**
     * 根据字符串值解析角色枚举
     *
     * @param value 角色字符串
     * @return 对应的枚举值，无法匹配时返回 USER
     */
    public static MessageRole fromValue(String value) {
        for (MessageRole role : values()) {
            if (role.value.equalsIgnoreCase(value)) {
                return role;
            }
        }
        return USER;
    }
}
