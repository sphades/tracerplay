// The SDL protocol and one session with the dash, in plain Kotlin: no Android, so it runs and is
// tested on the JVM against tools/mockdash.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    testLogging { events("passed", "failed"); showStandardStreams = true }
    // The session test starts tools/mockdash/mockdash.py.
    systemProperty("mockdash", rootProject.file("tools/mockdash/mockdash.py").absolutePath)
}
