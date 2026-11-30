pluginManagement {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
        maven(url = "https://plugins.gradle.org/m2/")
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "CIFS Documents Provider"

include(":app")
include(":common")
include(":data:data")
include(":data:storage:interfaces")
include(":data:storage:manager")
include(":data:storage:apache")
include(":data:storage:jcifsng")
include(":data:storage:smbj")
include(":domain")
include(":presentation")

includeBuild("tools/string_converter")
