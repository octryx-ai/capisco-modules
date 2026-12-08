// Mail for Capisco: IMAP inbound, SMTP outbound, OAuth, threading, identities and signatures - a module jar built
// against the module API only. Jakarta Mail and jsoup come from the host at runtime and are never bundled.
plugins {
    `java-library`
}

base {
    archivesName.set("capisco-mail")
}

val apiVersion = providers.gradleProperty("capiscoApiVersion").get()
val jakartaMail = "2.1.5"
val angusMail = "2.0.5"
val jsoup = "1.23.2"

// CommonMark is private to the mail jar. Include its classes and license, without its module descriptor.
val bundledMarkdown by configurations.creating
configurations.implementation.get().extendsFrom(bundledMarkdown)

dependencies {
    bundledMarkdown("org.commonmark:commonmark:0.33.0")

    // Provided by Capisco at runtime: never bundled into the module jar.
    compileOnly("ai.octryx:capisco-module-api:$apiVersion")
    compileOnly("jakarta.mail:jakarta.mail-api:$jakartaMail")
    compileOnly("org.eclipse.angus:angus-mail:$angusMail")
    compileOnly("org.jsoup:jsoup:$jsoup")

    testImplementation("ai.octryx:capisco-module-api:$apiVersion")
    testImplementation("jakarta.mail:jakarta.mail-api:$jakartaMail")
    testImplementation("org.eclipse.angus:angus-mail:$angusMail")
    testImplementation("org.jsoup:jsoup:$jsoup")
    // GreenMail (Apache 2.0): a local IMAP and SMTP server for the tests.
    testImplementation("com.icegreen:greenmail-junit5:2.1.17")

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
    from({ bundledMarkdown.map { zipTree(it) } }) {
        include("org/commonmark/**", "META-INF/LICENSE*")
        rename("LICENSE(\\..*)?", "COMMONMARK-LICENSE.txt")
    }
    manifest {
        attributes(
            "Implementation-Title" to "capisco-mail",
            "Implementation-Version" to project.version,
            "Capisco-Module-Id" to "capisco-mail",
        )
    }
    from(rootProject.file("LICENSE")) { into("META-INF") }
    from(rootProject.file("NOTICE")) { into("META-INF") }
}
