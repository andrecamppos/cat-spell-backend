import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.0"
    kotlin("plugin.spring") version "2.4.0"
    kotlin("plugin.jpa") version "2.4.0"
    id("org.springframework.boot") version "4.0.6"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.catspell"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

extra["spring-security.version"] = "7.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-flyway")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("io.jsonwebtoken:jjwt-api:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.12.6")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.hibernate.orm:hibernate-spatial")
    implementation("software.amazon.awssdk:s3:2.25.60")
    implementation("net.coobird:thumbnailator:0.4.20")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-api:2.8.8")
    implementation("com.bucket4j:bucket4j-core:8.10.1")
    implementation("com.github.ben-manes.caffeine:caffeine") // version managed by the Spring Boot BOM (D-18)
    implementation("com.google.firebase:firebase-admin:9.9.0")
    implementation("commons-codec:commons-codec") // version managed by the Spring Boot BOM (Base32 for TOTP)
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("com.h2database:h2")
    testImplementation("org.testcontainers:postgresql:1.20.6")
    testImplementation("org.testcontainers:junit-jupiter:1.20.6")
    testImplementation("io.mockk:mockk:1.13.11")
}

tasks.withType<Test> {
    useJUnitPlatform()
    maxHeapSize = "2g"
    environment("TESTCONTAINERS_RYUK_DISABLED", "true")
    if (System.getenv("DOCKER_HOST") == null) {
        // Windows exposes the Podman machine as a named pipe; macOS/Linux as a unix socket.
        val windows = System.getProperty("os.name").startsWith("Windows")
        val field = if (windows) "PodmanPipe" else "PodmanSocket"
        try {
            val process = ProcessBuilder("podman", "machine", "inspect", "--format", "{{.ConnectionInfo.$field.Path}}")
                .redirectErrorStream(true).start()
            val path = process.inputStream.bufferedReader().readText().trim()
            if (process.waitFor() == 0 && path.isNotEmpty()) {
                environment("DOCKER_HOST", if (windows) "npipe://" + path.replace('\\', '/') else "unix://$path")
            }
        } catch (_: Exception) { }
    }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}
