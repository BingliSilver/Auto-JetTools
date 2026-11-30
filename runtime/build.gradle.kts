plugins { `java-library` }

group = "com.lazerox.jettools"
version = "1.0.0"

java {
    // 本地调用组件独立于 IDEA 运行，可在 JDK 17 及以上的应用内使用。
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.compileJava {
    options.encoding = "UTF-8"
    options.release.set(17)
}
dependencies {
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.19.0")
    compileOnly("org.springframework.boot:spring-boot:3.5.7")
}
tasks.jar { archiveBaseName.set("auto-jettools-runtime") }
