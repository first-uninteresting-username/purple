plugins {
    kotlin("jvm") version "2.5.0"
    application
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation("com.google.genai:google-genai-kotlin:2.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
}

application { mainClass = "VerifyKt" }
