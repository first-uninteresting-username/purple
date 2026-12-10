plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.roborazzi) apply false
}

// GrapheneOS: Purple must never depend on Google Play services or Firebase.
// Fails resolution of any configuration in any project that pulls them in (directly or
// transitively). CI also greps the full dependency reports (tools/ci/check-no-gms.sh).
subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            val group = requested.group
            if (group.startsWith("com.google.android.gms") || group.startsWith("com.google.firebase")) {
                throw GradleException(
                    "Forbidden dependency ${requested.group}:${requested.name} in ${project.path} " +
                        "(no Google Play services / Firebase; see PLAN.md GrapheneOS section)",
                )
            }
        }
    }
}
