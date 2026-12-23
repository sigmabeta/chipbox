plugins {
    // Plain JVM: its callers are the desktop and Android apps' JVM test source sets. Depend on it with
    // `testImplementation` only.
    alias(libs.plugins.sage.jvm)
}

dependencies {
    api(projects.cbox.common.telemetry)
    // `TestCollector`, which the helpers extend.
    api(libs.sage.testing.testSupport)
    implementation(libs.kotlinx.coroutines.core)
}
