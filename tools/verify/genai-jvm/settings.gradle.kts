// Standalone N2(d) harness: not part of the app build. Run with tools/verify/genai-jvm/run.sh.
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral(); google() } }
rootProject.name = "genai-jvm-verify"
