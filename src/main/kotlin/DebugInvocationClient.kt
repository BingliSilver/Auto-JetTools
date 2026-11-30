package com.LazeroX

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import com.intellij.debugger.engine.JavaValue
import com.intellij.execution.process.OSProcessHandler
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.XValue
import com.sun.jdi.StringReference
import java.util.concurrent.CompletableFuture

/** 借用 IDEA 已连接的 Java 调试器，在用户选中的本地 JVM 内执行当前方法。 */
internal object DebugInvocationClient {
    private const val MAPPER = "new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()"

    /** 选中服务必须与调试会话的 PID 一致，防止多个服务同时调试时把调用发给其他 JVM。 */
    fun invoke(
        project: Project,
        target: LocalInvocationClient,
        method: JavaMethodTarget,
        arguments: JsonArray
    ): CompletableFuture<JsonElement> {
        val session = XDebuggerManager.getInstance(project).debugSessions.firstOrNull { candidate ->
            val handler = candidate.runContentDescriptor.processHandler as? OSProcessHandler
            handler?.process?.pid() == target.process.pid() && !candidate.isStopped &&
                candidate.debugProcess.editorsProvider.fileType == JavaFileType.INSTANCE
        } ?: error("Spring Boot 3 的 @Service 实例方法可用 IDEA 重新 Run 或 Debug 服务后直接调用。其他方法可使用 Debug 断点或登记公开方法。")
        check(session.isSuspended) { "未发现 Spring 本地调用通道。请用 IDEA 重新启动 Spring Boot 3 服务并等待启动完成。\n${pauseHint(method)}" }
        val frame = session.currentStackFrame ?: error(pauseHint(method))
        val evaluator = frame.evaluator ?: error(pauseHint(method))
        val completion = CompletableFuture<JsonElement>()

        // 使用当前帧的求值器保留断点处的 this、类加载器和访问上下文。
        evaluator.evaluate(expression(method, arguments), object : XDebuggerEvaluator.XEvaluationCallback {
            /** 提取 JVM 返回的原始字符串，避免调试器的预览截断或改写 JSON。 */
            override fun evaluated(result: XValue) {
                try {
                    val value = result as? JavaValue ?: error("Java 调试器未返回可读取的结果。")
                    value.descriptor.evaluateException?.let { throw it }
                    val json = if (method.returnsVoid) JsonNull.INSTANCE else {
                        val text = value.descriptor.value as? StringReference ?: error("调试器未返回 JSON 字符串。")
                        JsonParser.parseString(text.value())
                    }
                    completion.complete(json)
                } catch (error: Exception) {
                    completion.completeExceptionally(error)
                }
            }

            /** 保留调试器原始错误，实例方法失败时同时指出可用的断点上下文。 */
            override fun errorOccurred(errorMessage: String) {
                val guidance = if (method.isStatic) "" else "\n${pauseHint(method)}"
                completion.completeExceptionally(IllegalStateException(errorMessage + guidance))
            }
        }, frame.sourcePosition)
        return completion
    }

    /** 为当前调用生成 Java 表达式，将参数固定为声明类型以匹配源码选中的重载。 */
    private fun expression(method: JavaMethodTarget, arguments: JsonArray): String {
        val owner = method.owner.replace('$', '.')
        val receiver = if (method.isStatic) owner else "(($owner) this)"
        val parameterTypes = method.parameters.map { it.raw.replace('$', '.') }
        val parameterClasses = parameterTypes.joinToString("") { ", $it.class" }
        val values = parameterTypes.mapIndexed { index, type ->
            val argument = arguments[index]
            if (argument.isJsonNull) {
                "($type) null"
            } else {
                // 保留泛型参数，避免 JSON 数组或对象被 Jackson 读成原始 List/Map。
                val genericType = "$owner.class.getDeclaredMethod(\"${method.name}\"$parameterClasses).getGenericParameterTypes()[$index]"
                val json = StringUtil.escapeStringCharacters(argument.toString())
                "($type) $MAPPER.readValue(\"$json\", " +
                    "com.fasterxml.jackson.databind.type.TypeFactory.defaultInstance().constructType($genericType))"
            }
        }.joinToString(", ")
        val call = "$receiver.${method.name}($values)"
        // Jackson 在应用进程内读取结果，包括 record。void 方法只执行调用本身。
        return if (method.returnsVoid) call else "$MAPPER" +
            ".disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).writeValueAsString($call)"
    }

    /** 实例方法依赖断点所在栈帧中的业务对象，静态方法只需要一个暂停的 Java 栈帧。 */
    private fun pauseHint(method: JavaMethodTarget): String = if (method.isStatic) {
        "请先让所选服务在 Java 断点处暂停，再点击调用。"
    } else {
        "请让所选服务在 ${method.owner.substringAfterLast('.').replace('$', '.')} 的实例方法中命中断点，并选中该栈帧。"
    }
}
