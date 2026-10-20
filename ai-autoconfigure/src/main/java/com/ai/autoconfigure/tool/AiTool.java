package com.ai.autoconfigure.tool;

import com.ai.autoconfigure.model.ChatRequest.ToolDefinition;

import java.util.Map;

/**
 * AI 工具接口（function calling 场景）
 * <p>
 * 业务方实现此接口并注册为 Spring Bean，即可被 {@link AiToolRegistry} 自动发现，
 * 模型在 function calling 时可请求调用该工具。
 * <p>设计参考 LangChain4j Tool 注解的契约（name / description / parameters JSON schema / execute），
 * 但采用纯接口方式避免运行时反射开销，同时保持 provider-agnostic。</p>
 *
 * <h3>最简实现示例：</h3>
 * <pre>{@code
 * @Component
 * public class WeatherTool implements AiTool {
 *     @Override public String getName() { return "get_weather"; }
 *     @Override public String getDescription() { return "获取指定城市的天气"; }
 *     @Override public Map<String, Object> getParametersSchema() {
 *         // 返回 JSON Schema 对象（直接传给模型 API 的 parameters 字段）
 *         Map<String, Object> city = new HashMap<>();
 *         city.put("type", "string");
 *         city.put("description", "城市名称，如 北京 / Shanghai");
 *         Map<String, Object> props = new HashMap<>();
 *         props.put("city", city);
 *         Map<String, Object> schema = new HashMap<>();
 *         schema.put("type", "object");
 *         schema.put("properties", props);
 *         schema.put("required", Arrays.asList("city"));
 *         return schema;
 *     }
 *     @Override public String execute(Map<String, Object> args) {
 *         String city = (String) args.get("city");
 *         return "{\"city\":\"" + city + "\",\"temp\":25,\"condition\":\"晴\"}";
 *     }
 * }
 * }</pre>
 *
 * @author ai-autoconfigure
 */
public interface AiTool {

    /**
     * 工具函数名（模型调用时以此名标识）。
     * <p>须与模型返回的 tool_calls[i].function.name 完全一致。</p>
     */
    String getName();

    /**
     * 工具描述（模型据此决定何时调用此工具）。
     * <p>建议写清楚：工具做什么事、参数含义、返回值格式。</p>
     */
    String getDescription();

    /**
     * 参数 JSON Schema 对象。
     * <p>直接传给模型 API 的 {@code tools[].function.parameters} 字段，
     * 遵循 JSON Schema 标准（type=object + properties + required）。</p>
     *
     * @return JSON Schema 对象（Map 形式，Jackson 会自动序列化为 JSON 对象）
     */
    Map<String, Object> getParametersSchema();

    /**
     * 执行工具逻辑。
     *
     * @param args 模型传入的参数（已从 tool_calls[i].function.arguments JSON 解析为 Map）
     * @return 工具执行结果文本（建议返回 JSON 字符串，便于模型理解；纯文本也可）
     * @throws Exception 工具执行异常会被 AiAgentExecutor 捕获并作为错误消息回传给模型
     */
    String execute(Map<String, Object> args) throws Exception;

    /**
     * 转换为模型 API 可识别的 {@link ToolDefinition}。
     * <p>默认实现可满足绝大多数场景，子类可覆盖自定义。</p>
     */
    default ToolDefinition toToolDefinition() {
        return new ToolDefinition(getName(), getDescription(), getParametersSchema());
    }
}
