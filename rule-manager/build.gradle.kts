// Generic Rule Manager module for Capisco — built against capisco-module-api only.
plugins {
    `java-library`
}

base {
    archivesName.set("capisco-rule-manager")
}

val apiVersion = providers.gradleProperty("capiscoApiVersion").get()
val hostBootVersion = "4.0.8"

dependencies {
    // Provided by Capisco at runtime: never bundled into the module jar.
    compileOnly("ai.octryx:capisco-module-api:$apiVersion")
    compileOnly(platform("org.springframework.boot:spring-boot-dependencies:$hostBootVersion"))
    compileOnly("org.springframework.boot:spring-boot-starter-web")
    compileOnly("org.springframework.boot:spring-boot-starter-jdbc")
    compileOnly("org.springframework.boot:spring-boot-starter-security")
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.21.2")

    testImplementation("ai.octryx:capisco-module-api:$apiVersion")
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:$hostBootVersion"))
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("org.springframework.boot:spring-boot-starter-security")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.21.2")
    testImplementation("com.h2database:h2") { version { strictly("2.1.214") } }
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.mockito:mockito-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "capisco-rule-manager",
            "Implementation-Version" to project.version,
            "Capisco-Module-Id" to "rule-manager",
        )
    }
    from(rootProject.file("LICENSE")) { into("META-INF") }
    from(rootProject.file("NOTICE")) { into("META-INF") }
}
