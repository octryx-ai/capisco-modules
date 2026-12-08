// Shared settings of all module projects.
subprojects {
    group = "ai.octryx.capisco.modules"
    version = "0.0.6"

    repositories {
        if (providers.gradleProperty("capisco.api").getOrElse("composite") == "mavenLocal") mavenLocal()
        mavenCentral()
    }

    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
        }
        tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
        tasks.withType<Test>().configureEach { useJUnitPlatform() }
    }
}
