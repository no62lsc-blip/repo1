import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}

tasks.test {
    // 실제 데이터 평가 테스트가 samples/raw 를 찾을 수 있게
    systemProperty("samples.dir", rootProject.file("samples").absolutePath)
    project.findProperty("miner.threshold")?.let { systemProperty("miner.threshold", it.toString()) }
    testLogging {
        showStandardStreams = true
    }
}
