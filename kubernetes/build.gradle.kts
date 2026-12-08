// Kubernetes (nodes and node pools with requested against allocatable resources, read only) connector type for Capisco - a module jar built against the module API only.
plugins {
    `java-library`
}

base {
    archivesName.set("capisco-connector-kubernetes")
}

val apiVersion = providers.gradleProperty("capiscoApiVersion").get()

dependencies {
    // Provided by Capisco at runtime: never bundled into the module jar.
    compileOnly("ai.octryx:capisco-module-api:$apiVersion")
    testImplementation("ai.octryx:capisco-module-api:$apiVersion")

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "capisco-connector-kubernetes",
            "Implementation-Version" to project.version,
            "Capisco-Module-Id" to "capisco-connector-kubernetes",
        )
    }
    from(rootProject.file("LICENSE")) { into("META-INF") }
    from(rootProject.file("NOTICE")) { into("META-INF") }
}
