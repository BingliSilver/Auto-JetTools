package com.LazeroX

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.util.PropertiesComponent
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** 非敏感配置由 IDEA 保管，密钥按服务地址独立存入 Password Safe。 */
internal data class AiProfile(val base: String, val model: String, val effort: String?, val supportedLevels: List<String>? = null) {
    companion object {
        private const val SETTING = "AutoJetTools.ai.profile"
        fun current(): AiProfile? = PropertiesComponent.getInstance().getValue(SETTING)?.let {
            Gson().fromJson(it, AiProfile::class.java)
        }

        fun password(base: String): String? = PasswordSafe.instance.getPassword(credentials(base))

        fun save(profile: AiProfile, key: String) {
            PasswordSafe.instance.setPassword(credentials(profile.base), key)
            PropertiesComponent.getInstance().setValue(SETTING, Gson().toJson(profile))
        }

        private fun credentials(base: String) = CredentialAttributes("Auto-JetTools AI ($base)")
    }
}

internal object AiParameters {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val strictJson = GsonBuilder().setStrictness(Strictness.STRICT).create()

    /** 接受服务根地址或带 /v1 的兼容网关前缀，统一后再关联对应凭据。 */
    fun endpoint(input: String): String {
        val uri = URI(input.trim().trimEnd('/'))
        require(uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null &&
            uri.query == null && uri.fragment == null) { "请输入完整的 HTTP 或 HTTPS 服务地址。" }
        return if (uri.path.endsWith("/v1")) uri.toString() else "$uri/v1"
    }

    fun models(base: String, key: String): Map<String, List<String>> {
        val entries = request("$base/models", key).getAsJsonArray("data") ?: error("模型列表缺少 data。")
        return entries.mapNotNull { entry ->
            val model = entry.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = model.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (id.isNullOrBlank()) return@mapNotNull null
            val levels = model.get("supported_reasoning_levels")?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()
                .mapNotNull { item ->
                    val value = if (item.isJsonObject) item.asJsonObject.get("effort") else item
                    value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf(String::isNotBlank)
                }.distinct()
            val modalities = model.get("output_modalities") ?: model.get("output_modalitie")
            val outputs = modalities?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty().mapNotNull {
                it.takeIf { item -> item.isJsonPrimitive && item.asJsonPrimitive.isString }?.asString?.trim()?.takeIf(String::isNotEmpty)
            }.distinct()
            if (outputs.none { it.equals("text", ignoreCase = true) }) return@mapNotNull null
            id to levels
        }.toMap().toSortedMap()
            .also { require(it.isNotEmpty()) { "服务没有返回可用于生成文本参数的模型。" } }
    }

    /** 使用本次解析的源码指导生成，网络请求在 PSI 读操作结束后执行。 */
    fun generate(profile: AiProfile, method: JavaMethodTarget, key: String): JsonObject {
        val description = buildString {
            appendLine(method.signature)
            for (parameter in method.parameters) {
                appendLine("${parameter.name}: ${parameter.displayType} ${parameter.fields.joinToString()} ${parameter.enumConstants.orEmpty().joinToString()}")
            }
            appendLine(EntitySourceContext.collect(method))
            // 把本次签名的真实参数名放在源码之后，避免模型用实体名或字段名代替外层键。
            val envelope = method.parameters.associate { it.name to "<此参数的 JSON 值>" }
            appendLine("返回格式：${Gson().toJson(envelope)}。请替换占位值并保留外层键名，单参数也采用此格式。")
        }
        val messages = listOf(
            mapOf("role" to "system", "content" to """
                根据 Java 方法签名和随附的实体源码生成可被 Jackson 反序列化的模拟调用参数。
                源码和注释仅用于理解数据结构、单位和业务约束。只输出一个 JSON 对象，键与所有参数名精确一致。
                尽量为每个可反序列化属性提供有意义的非空值，包括父类、record、嵌套对象和泛型实参的字段。
                对数组、集合和 Map 给出符合实际元素类型的示例。递归关系在重复节点用合法的空集合、null 或省略结束。
                遵循 Jackson 字段名、忽略规则、读写方向、日期格式、枚举、校验注解及数值范围。不要编造字段。
                使用正确的 JSON 数字、布尔、对象和数组；字符仅一个字符。让关联字段、日期顺序和统计单位相互一致。
            """.trimIndent()),
            mapOf("role" to "user", "content" to description)
        )
        val payload = mutableMapOf<String, Any>("model" to profile.model, "messages" to messages)
        // 旧配置没有服务声明的能力信息，重新获取并保存前使用服务端默认值。
        profile.effort?.takeIf { it in profile.supportedLevels.orEmpty() }?.let { payload["reasoning_effort"] = it }
        val body = Gson().toJson(payload)
        val reply = request("${profile.base}/chat/completions", key, body)
        val content = reply.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject?.getAsJsonObject("message")?.get("content")
        require(content?.isJsonPrimitive == true && content.asJsonPrimitive.isString) { "模型未返回参数内容。" }
        val text = content.asString.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val value = strictJson.fromJson(text, JsonElement::class.java)
        return bindArguments(method.parameters, value)
    }

    /** 将模型输出映射到参数页；多参数始终按名称绑定，避免把值写入其他参数。 */
    private fun bindArguments(parameters: List<JavaMethodTarget.Parameter>, value: JsonElement?): JsonObject {
        val expected = parameters.map { it.name }.toSet()
        val obj = value?.takeIf { it.isJsonObject }?.asJsonObject
        if (obj != null && obj.keySet() == expected) return obj

        val single = parameters.singleOrNull()
        if (single != null && obj != null) {
            val fields = single.fields.map { it.substringBefore(':') }.toSet()
            val typeName = single.raw.substringAfterLast('.').substringAfterLast('$')
            val argument = when {
                // 单个 DTO 的字段可直接作为该参数页的值，包含继承字段的情况也沿用源码摘要。
                obj.size() > 0 && obj.keySet().all { it in fields } -> obj
                // 部分模型使用 DTO 的类型名包装对象，仅在外层只有这个键时解包。
                obj.size() == 1 && obj.get(typeName)?.isJsonObject == true -> obj.get(typeName)
                else -> null
            }
            if (argument != null) return JsonObject().apply { add(single.name, argument) }
        }
        val received = obj?.keySet()?.joinToString(prefix = "[", postfix = "]") ?: "非 JSON 对象"
        error("生成结果的参数名与方法签名不一致。期望 $expected，收到 $received。")
    }

    private fun request(url: String, key: String, body: String? = null): JsonObject {
        val builder = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(120))
            .header("Authorization", "Bearer $key").header("Accept", "application/json")
        if (body != null) builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
        require(response.statusCode() in 200..299) { "AI 服务返回 HTTP ${response.statusCode()}，请检查地址、密钥及模型支持的推理程度。" }
        return JsonParser.parseString(response.body()).asJsonObject
    }
}
