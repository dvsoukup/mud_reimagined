import com.google.protobuf.gradle.id

plugins {
    kotlin("jvm") version "2.1.0"
    id("com.google.protobuf") version "0.9.4"
    application
}

group = "com.mudreimagined"
version = "0.1.0"

repositories {
    mavenCentral()
}

val ktorVersion = "3.0.3"
val koinVersion = "4.0.0"
val protobufVersion = "4.29.3"
val logbackVersion = "1.5.16"
val postgresVersion = "42.7.5"
val hikariVersion = "6.2.1"

dependencies {
    // Ktor Server
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-netty-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-websockets-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-call-logging-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-status-pages-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-config-yaml-jvm:$ktorVersion")

    // Dependency Injection (Koin)
    implementation("io.insert-koin:koin-ktor:$koinVersion")
    implementation("io.insert-koin:koin-logger-slf4j:$koinVersion")

    // Protocol Buffers (Kotlin + Java runtime)
    implementation("com.google.protobuf:protobuf-kotlin:$protobufVersion")

    // PostgreSQL & Connection Pooling
    implementation("org.postgresql:postgresql:$postgresVersion")
    implementation("com.zaxxer:HikariCP:$hikariVersion")

    // Logging
    implementation("ch.qos.logback:logback-classic:$logbackVersion")

    // Testing
    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host-jvm:$ktorVersion")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

application {
    mainClass.set("com.mudreimagined.ApplicationKt")
}

// Point Protobuf plugin at the repository's shared ../proto directory
// Support unit tests co-located right next to implementations (*Test.kt in src/main/kotlin)
sourceSets {
    main {
        kotlin {
            exclude("**/*Test.kt")
        }
        proto {
            srcDir("../proto")
        }
    }
    test {
        kotlin {
            srcDir("src/main/kotlin")
            include("**/*Test.kt")
        }
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:$protobufVersion"
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                id("kotlin")
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
}
