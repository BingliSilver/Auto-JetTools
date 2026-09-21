import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.changelog")
    id("org.jetbrains.intellij.platform")
}

// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    testImplementation(libs.junit)

    // Proto 格式化需要按 wire type 读取无 schema 的二进制字段，版本与参考实现保持一致。
    implementation("com.google.protobuf:protobuf-java:3.21.12")

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        intellijIdea("2025.3.5")
        testFramework(TestFrameworkType.Platform)

        // Add plugin dependencies for compilation here, for example:
        // bundledPlugin("com.intellij.java")
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            // 以实际编译使用的 2025.3.5 构建号作为最低版本，避免向更旧平台错误开放安装。
            sinceBuild = "253.33514.17"
            // 262.* 覆盖 IDEA 2026.2.1（262.9437.185）以及同系列后续补丁版本。
            untilBuild = "262.*"
        }
    }
}
