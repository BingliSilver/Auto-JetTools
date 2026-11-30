package com.LazeroX

import com.intellij.execution.RunConfigurationExtension
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunnerSettings
import java.nio.file.Files
import java.nio.file.Path

/** 在 IDEA 本机启动 Boot 应用时附带开发组件，让业务工程无需修改依赖。 */
internal class SpringInvocationExtension : RunConfigurationExtension() {
    override fun isApplicableFor(configuration: RunConfigurationBase<*>): Boolean =
        configuration.type.id in setOf("Application", "SpringBootApplicationConfigurationType")

    override fun <T : RunConfigurationBase<*>> updateJavaParameters(
        configuration: T, params: JavaParameters, runnerSettings: RunnerSettings?
    ) {
        val jars = params.classPath.pathList.map { Path.of(it).fileName?.toString().orEmpty() }
        if (jars.none { it.startsWith("spring-boot-2.") || it.startsWith("spring-boot-3.") } || jars.none { it.startsWith("jackson-databind-") }) return
        // 监听器和服务端必须来自同一构建；业务工程可能已经依赖了仅支持手动登记的旧版运行时。
        params.classPath.addFirst(runtimeJar.toString())
        params.vmParametersList.add("-Dauto.jettools.local.spring=true")
    }

    companion object {
        /** 同一个插件类加载器共用一个只读副本，避免并行启动覆盖正在使用的 JAR。 */
        private val runtimeJar: Path by lazy {
            val jar = Files.createTempFile("auto-jettools-spring-", ".jar")
            jar.toFile().deleteOnExit()
            requireNotNull(SpringInvocationExtension::class.java.getResourceAsStream("/runtime/auto-jettools-runtime.jar")).use { input ->
                Files.newOutputStream(jar).use { output -> input.copyTo(output) }
            }
            jar
        }
    }
}
