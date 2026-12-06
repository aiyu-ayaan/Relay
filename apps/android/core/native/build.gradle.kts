plugins {
    alias(libs.plugins.android.library)
}

// crates/relay-core is built per ABI by cargo-ndk into src/main/jniLibs before Gradle packages it.
// `-Pabis=x86_64` narrows it for a quick emulator build.
val rustAbis: List<String> = (findProperty("abis") as String?)?.split(',')?.map { it.trim() }
    ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")

val buildRustCore by tasks.registering(Exec::class) {
    val repo = rootProject.projectDir.parentFile.parentFile
    val release = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
    workingDir = repo
    commandLine(
        buildList {
            add("cargo"); add("ndk")
            rustAbis.forEach { add("-t"); add(it) }
            add("-o"); add(project.file("src/main/jniLibs").absolutePath)
            add("build"); add("-p"); add("relay-core")
            if (release) add("--release")
        },
    )
    inputs.dir(File(repo, "crates/relay-core/src"))
    inputs.file(File(repo, "crates/relay-core/Cargo.toml"))
    inputs.property("abis", rustAbis)
    inputs.property("release", release)
    outputs.dir(project.file("src/main/jniLibs"))
}
tasks.named("preBuild") { dependsOn(buildRustCore) }

android {
    namespace = "com.aiyu.relay.core.nativelib"
    defaultConfig {
        ndk { abiFilters += rustAbis }
        consumerProguardFiles("consumer-rules.pro")
    }
}
