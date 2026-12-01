plugins { `java-library` }

group = "com.lazerox.jettools"
version = "1.0.0"

java {
    // 本地调用组件独立于 IDEA 运行，可在 JDK 8 及以上的应用内使用。
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}
tasks.compileJava {
    options.encoding = "UTF-8"
    options.release.set(8)
}
dependencies {
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.9.10.8")
    compileOnly("org.springframework.boot:spring-boot:2.0.9.RELEASE")
    compileOnly("org.springframework.boot:spring-boot-autoconfigure:2.0.9.RELEASE")
}
tasks.jar { archiveBaseName.set("auto-jettools-runtime") }
