plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// Hard rule 6 (CLAUDE.md): user-visible strings live only in :core:strings, so translation happens in one place.
val checkStringsOnlyInCoreStrings by tasks.registering {
    val offenders = fileTree(projectDir) {
        include("**/src/**/res/values*/strings.xml", "**/src/**/res/values*/plurals.xml")
        exclude("core/strings/**", "**/build/**")
    }.files.map { it.relativeTo(projectDir).path }
    doLast { check(offenders.isEmpty()) { "String resources must live in :core:strings only, found: $offenders" } }
}
subprojects {
    tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(rootProject.tasks.named("checkStringsOnlyInCoreStrings")) }
}

// Shared Android setup for every library module, so each build file only lists what is particular to it.
subprojects {
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            compileSdk = 37
            defaultConfig { minSdk = 31 } // D9
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
        }
    }
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
        compilerOptions {
            // M3 Expressive is still experimental in material3 1.5 alphas.
            optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
        }
    }
}
