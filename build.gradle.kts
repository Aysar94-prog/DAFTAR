plugins {
    base
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
}

// Fails the build on floating-point money or money in Log calls (see buildSrc/MoneyGuard.kt).
val moneyGuard = tasks.register("moneyGuard") {
    group = "verification"
    description = "Rejects Double/Float money fields and logging of money values."
    val sources = fileTree(rootDir) {
        include("**/src/main/**", "**/src/debug/**", "**/src/release/**")
        exclude("**/build/**", "buildSrc/**")
    }
    inputs.files(sources)
    val root = rootDir
    doLast {
        val violations = MoneyGuard.scanTree(root)
        if (violations.isNotEmpty()) {
            throw GradleException("Money guard failed:\n" + violations.joinToString("\n"))
        }
        logger.lifecycle("Money guard: no violations.")
    }
}

tasks.named("check") { dependsOn(moneyGuard) }
