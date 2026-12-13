import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    application
}

group = "com.example"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("io.modelcontextprotocol:kotlin-sdk-client:0.16.0")
    implementation("io.modelcontextprotocol:kotlin-sdk-server:0.16.0")
    implementation("io.ktor:ktor-client-core:3.0.1")
    implementation("io.ktor:ktor-client-cio:3.0.1")
    implementation("io.ktor:ktor-server-core:3.0.1")
    implementation("io.ktor:ktor-server-netty:3.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.knuddels:jtokkit:1.1.0")
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")
    testImplementation(kotlin("test-junit5"))
    testImplementation("io.ktor:ktor-server-test-host:3.0.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(27)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_26)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_26
    targetCompatibility = JavaVersion.VERSION_26
}

application {
    mainClass.set("MainKt")
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

tasks.register<JavaExec>("runWeb") {
    group = "application"
    description = "Starts the Everyday AI Lab local web interface."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("WebServerKt")
}

tasks.register<JavaExec>("runTelegramBot") {
    group = "application"
    description = "Starts the Day 27 Telegram bot backed by local Ollama."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("day27.Day27TelegramBotKt")
}

tasks.register<JavaExec>("runDay28Evaluation") {
    group = "application"
    description = "Runs the Day 28 fully local RAG evaluation against Ollama."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("day28.Day28LocalRagKt")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("runDay30") {
    group = "application"
    description = "Runs the Day 30 hybrid local/cloud router or its proxy server."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("day30.Day30HybridKt")
}

tasks.register<JavaExec>("runDay30Evaluation") {
    group = "application"
    description = "Runs the Day 30 20-request hybrid routing evaluation."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("day30.Day30HybridKt")
    args("--evaluate")
}

tasks.register<JavaExec>("runDay30Proxy") {
    group = "application"
    description = "Starts the Day 30 local proxy that keeps the cloud key server-side."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("day30.Day30HybridKt")
    args("--server")
}

tasks.test {
    useJUnitPlatform()
}
