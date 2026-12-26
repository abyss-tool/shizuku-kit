plugins {
    alias(libs.plugins.kotlin.jvm)
}

group = "com.abyss.tools"
version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}
