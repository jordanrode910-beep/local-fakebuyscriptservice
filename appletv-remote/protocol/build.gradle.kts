plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api("org.bouncycastle:bcprov-jdk18on:1.78.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

// Integration test against a simulated Apple TV (see tools/fake_atv.py)
val testSrc = sourceSets.create("itest") {
    kotlin.srcDir("src/test/kotlin")
    compileClasspath += sourceSets.main.get().output + configurations.runtimeClasspath.get()
    runtimeClasspath += output + compileClasspath
}
tasks.register<JavaExec>("itest") {
    classpath = testSrc.runtimeClasspath
    mainClass.set(project.findProperty("itestMain") as String? ?: "ItestKt")
    args = (project.findProperty("itestArgs") as String? ?: "").split(" ").filter { it.isNotBlank() }
}
