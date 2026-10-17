package com.ai.autoconfigure.properties;

/**
 * 代理配置属性
 *
 * @author ai-autoconfigure
 */
public class ProxyProperties {

    /** 代理主机地址 */
    private String host;

    /** 代理端口 */
    private Integer port;

    /** 代理认证用户名（可选，未配置时不启用认证） */
    private String username;

    /** 代理认证密码（可选） */
    private String password;

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public Integer getPort() {
        return port;
    }

    public void setPort(Integer port) {
        this.port = port;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }
}
