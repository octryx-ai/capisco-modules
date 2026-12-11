// Each subproject is one module jar, built only against the Capisco module API; -Pcapisco.api picks its source:
// composite (default, the core checkout at -Pcapisco.core, default ../capisco, which also enables "integration"),
// mavenLocal or repository (Maven Central).
rootProject.name = "capisco-modules"

val apiFrom = providers.gradleProperty("capisco.api").getOrElse("composite")
val coreDir = providers.gradleProperty("capisco.core").getOrElse("../capisco")

if (apiFrom == "composite") {
    includeBuild("$coreDir/backend")
}

include("prometheus")
include("mail")
include("loki")
include("tempo")
include("search")
include("jupyterhub")
include("airflow")
include("mlflow")
include("iceberg")
include("kubernetes")
include("rule-manager")
if (apiFrom == "composite") {
    include("integration")
}
