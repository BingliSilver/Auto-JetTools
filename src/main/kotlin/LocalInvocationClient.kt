package com.LazeroX

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ModuleBasedConfiguration
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.ui.RunContentManager
import com.intellij.openapi.project.Project
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** 会话由当前项目的运行进程和启动时间共同标识，避免 PID 重用时选中旧服务。 */
internal data class LocalInvocationClient(val name: String, val process: ProcessHandle, val modules: Set<String>) {
    private val descriptor: Path
        get() = Path.of(System.getProperty("user.home"), ".auto-jettools", "sessions", "${process.pid()}.json")

    private val springDescriptor: Path get() = descriptor.resolveSibling("${process.pid()}.spring.json")
    fun hasSpringSession(): Boolean = process.isAlive && Files.isRegularFile(springDescriptor)

    override fun toString() = "$name (${process.pid()})"

    /** 会话文件由目标 JVM 发布，进程出现在 IDEA 列表中时可能尚未启动本地调用组件。 */
    fun hasRuntimeSession(): Boolean = process.isAlive && Files.isRegularFile(descriptor)

    /** 在后台连接服务登记的回环端口；每次点击只发送一次业务请求。 */
    fun invoke(key: String, arguments: JsonArray, spring: Boolean, onUnresolved: (String) -> Unit): JsonElement? {
        val file = if (spring) springDescriptor else descriptor
        require(process.isAlive && Files.isRegularFile(file)) { "本地调用组件会话已失效，请确认应用仍在运行并重新选择服务。" }
        val info = Files.newBufferedReader(file).use { JsonParser.parseReader(it).asJsonObject }
        val processStarted = process.info().startInstant().orElseThrow().toEpochMilli()
        // 老版本描述符记录操作系统启动时间。Java 8 运行时记录稍晚的 JVM 启动时间，旧 PID 的记录早于新进程。
        val sameProcess = info.get("jvmStarted")?.let { it.asLong >= processStarted } ?: (info.get("started").asLong == processStarted)
        require(sameProcess) { "服务已重启，请重新选择。" }
        val port = info.get("port").asInt
        require(port in 1..65535) { "无效的本地服务端口" }
        val payload = JsonObject().apply { addProperty("method", key); add("arguments", arguments) }
            .toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= 1024 * 1024) { "参数超过 1 MiB" }
        val connection = URI("http://127.0.0.1:$port/invoke").toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 3000
            connection.readTimeout = 30000
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(payload.size)
            connection.setRequestProperty("Authorization", "Bearer ${info.get("token").asString}")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(payload) }
            require(connection.responseCode == 200) { "本地服务返回 HTTP ${connection.responseCode}" }
            val reply = connection.inputStream.bufferedReader(Charsets.UTF_8).use { JsonParser.parseReader(it).asJsonObject }
            if (reply.get("unresolved")?.asBoolean == true) {
                // 旧运行时只返回通用的签名查找错误，仍保留服务端原话供排查。
                onUnresolved(reply.get("error")?.asString?.removePrefix("java.lang.IllegalArgumentException: ") ?: "未找到方法 $key")
                return null
            }
            reply.get("error")?.let { throw IllegalArgumentException(it.asString) }
            return requireNotNull(reply.get("value")) { "服务响应缺少返回值" }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** 只从当前项目 Run/Debug 描述符取得目标 PID，不扫描系统进程。 */
        fun sessions(project: Project): List<LocalInvocationClient> = RunContentManager.getInstance(project)
            .allDescriptors.mapNotNull { descriptor ->
                val handler = descriptor.processHandler as? OSProcessHandler ?: return@mapNotNull null
                if (handler.isProcessTerminated || handler.isProcessTerminating) return@mapNotNull null
                val modules = RunManager.getInstance(project).allSettings.filter {
                    it.name == descriptor.runConfigurationName && it.type.id == descriptor.runConfigurationTypeId
                }.mapNotNull {
                    (it.configuration as? ModuleBasedConfiguration<*, *>)?.configurationModule?.module?.name
                }.toSet()
                LocalInvocationClient(descriptor.displayName, handler.process.toHandle(), modules)
            }.distinctBy { it.process.pid() }
    }
}
