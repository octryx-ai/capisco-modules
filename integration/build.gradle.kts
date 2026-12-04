// Integration check (composite build only): the module jars on the class path of the real Capisco core.
// The test drives the core's own connector discovery and registry - no Spring context, no database.
plugins {
    java
}

val bootVersion = "4.0.8"

dependencies {
    // The core (ai.octryx:capisco) from the composite build, with its runtime dependencies on the test class path.
    testImplementation("ai.octryx:capisco")
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:$bootVersion"))
    // The module under test, exactly as shipped: its jar (with META-INF/services) on the class path.
    testRuntimeOnly(project(":prometheus"))
    testImplementation(project(":prometheus")) { because("the test names the module's provider class") }

    testImplementation("org.junit.jupiter:junit-jupiter")
    testCompileOnly("org.apiguardian:apiguardian-api:1.1.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The core declares most libraries as implementation dependencies; the test compiles against the core's classes
// and needs the types in their signatures, so the compile class path resolves the runtime variants as well.
configurations.testCompileClasspath {
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}

// Nothing to ship: this project only tests.
tasks.jar { enabled = false }
