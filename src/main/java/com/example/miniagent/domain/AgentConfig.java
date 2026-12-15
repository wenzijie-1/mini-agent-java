// 文件：src/main/java/com/example/miniagent/domain/AgentConfig.java
package com.example.miniagent.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 全局配置：LLM 接入信息 + Runtime 行为参数。
 * 配置文件放在 classpath 根目录：src/main/resources/agent.properties
 */
public class AgentConfig {

    /** classpath 下的配置文件名。 */
    private static final String CONFIG_FILE = "agent.properties";

    private String baseUrl;
    private String apiKey;
    private String model;
    private int maxLoopTurns;
    private int maxContextTurns;
    private int maxContextChars;
    private int retryCount;
    private int timeoutSeconds;

    /** 无参构造。 */
    public AgentConfig() {
    }

    /** 全参构造。 */
    public AgentConfig(String baseUrl, String apiKey, String model,
                       int maxLoopTurns, int maxContextTurns, int maxContextChars,
                       int retryCount, int timeoutSeconds) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.maxLoopTurns = maxLoopTurns;
        this.maxContextTurns = maxContextTurns;
        this.maxContextChars = maxContextChars;
        this.retryCount = retryCount;
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * 从 classpath 下的 agent.properties 加载配置。
     * 文件缺失时抛 IllegalStateException；单项缺失时使用内置默认值。
     */
    public static AgentConfig loadFromProperties() {
        Properties props = new Properties();
        try (InputStream in = AgentConfig.class.getClassLoader().getResourceAsStream(CONFIG_FILE)) {
            if (in == null) {
                throw new IllegalStateException("classpath 下未找到配置文件：" + CONFIG_FILE);
            }
            // 用 UTF-8 显式读取，保证 properties 里的中文注释/取值不乱码
            props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("读取配置文件失败：" + CONFIG_FILE, e);
        }

        AgentConfig config = new AgentConfig();
        config.setBaseUrl(props.getProperty("baseUrl", "").trim());
        config.setApiKey(props.getProperty("apiKey", "").trim());
        config.setModel(props.getProperty("model", "").trim());
        config.setMaxLoopTurns(intProp(props, "maxLoopTurns", 5));
        config.setMaxContextTurns(intProp(props, "maxContextTurns", 10));
        config.setMaxContextChars(intProp(props, "maxContextChars", 8000));
        config.setRetryCount(intProp(props, "retryCount", 2));
        config.setTimeoutSeconds(intProp(props, "timeoutSeconds", 30));
        return config;
    }

    /** 读取 int 配置项，缺失或格式非法时回退到默认值。 */
    private static int intProp(Properties props, String key, int defaultValue) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    // ==================== getter / setter ====================

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getMaxLoopTurns() {
        return maxLoopTurns;
    }

    public void setMaxLoopTurns(int maxLoopTurns) {
        this.maxLoopTurns = maxLoopTurns;
    }

    public int getMaxContextTurns() {
        return maxContextTurns;
    }

    public void setMaxContextTurns(int maxContextTurns) {
        this.maxContextTurns = maxContextTurns;
    }

    public int getMaxContextChars() {
        return maxContextChars;
    }

    public void setMaxContextChars(int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public String toString() {
        return "AgentConfig{baseUrl='" + baseUrl + "', apiKey='"
                + (apiKey == null || apiKey.isEmpty() ? "(空)" : "***")
                + "', model='" + model + "', maxLoopTurns=" + maxLoopTurns
                + ", maxContextTurns=" + maxContextTurns
                + ", maxContextChars=" + maxContextChars
                + ", retryCount=" + retryCount
                + ", timeoutSeconds=" + timeoutSeconds + '}';
    }
}