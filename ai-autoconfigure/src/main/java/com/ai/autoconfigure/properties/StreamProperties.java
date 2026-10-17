package com.ai.autoconfigure.properties;

/**
 * 流式响应配置属性
 *
 * @author ai-autoconfigure
 */
public class StreamProperties {

    /** 是否启用流式响应，默认 false */
    private boolean enable = false;

    public boolean isEnable() {
        return enable;
    }

    public void setEnable(boolean enable) {
        this.enable = enable;
    }
}
