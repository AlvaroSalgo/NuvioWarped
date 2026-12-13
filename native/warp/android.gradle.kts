// NuvioWarped: builds the Cloudflare WARP helper (Go, from AnantPlay, MIT) for each ABI.
// Applied by app/build.gradle.kts. Needs Go 1.26+ and the NDK set in android.ndkVersion.
// A PIE executable is named lib*.so solely so PackageManager installs it in the executable
// nativeLibraryDir. WarpManager launches it; it is never loaded through JNI.
val warpRoot = rootProject.file("native/warp")
val warpSdk = File(extra["usenetSdkDirectory"] as String)
val warpNdk = File(warpSdk, "ndk/${extra["usenetNdkVersion"] as String}")
val warpWindows = System.getProperty("os.name").startsWith("Windows")
val warpHost = if (warpWindows) "windows-x86_64"
    else if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
val warpToolchain = File(warpNdk, "toolchains/llvm/prebuilt/$warpHost/bin")
val warpGo = providers.gradleProperty("warpGo").orElse(providers.environmentVariable("GO_EXECUTABLE")).orElse("go")
// Comma-separated ABIs to build (default: all four). -PwarpAbis=armeabi-v7a speeds up local builds.
val warpAbiFilter = providers.gradleProperty("warpAbis").orNull?.split(",")?.map { it.trim() }?.toSet()
val warpAbis = mapOf(
    "arm64-v8a" to Pair("arm64", "aarch64-linux-android"),
    "armeabi-v7a" to Pair("arm", "armv7a-linux-androideabi"),
    "x86_64" to Pair("amd64", "x86_64-linux-android"),
    "x86" to Pair("386", "i686-linux-android"),
).filterKeys { warpAbiFilter == null || it in warpAbiFilter }

val warpBuildTasks = warpAbis.map { (abi, target) ->
    tasks.register("buildWarp${abi.replace("-", "").replace("_", "")}") {
        val output = layout.buildDirectory.file("generated/warp/jniLibs/$abi/libwarp.so")
        inputs.files(fileTree(warpRoot) { include("*.go", "go.mod", "go.sum"); exclude("*_test.go") })
        inputs.property("ndk", warpNdk.name)
        outputs.file(output)
        doLast {
            val out = output.get().asFile
            out.parentFile.mkdirs()
            val cc = File(warpToolchain, "${target.second}24-clang" + if (warpWindows) ".cmd" else "")
            check(cc.exists()) { "NDK clang not found: $cc" }
            val process = ProcessBuilder(
                warpGo.get(), "build", "-trimpath", "-buildmode=pie", "-ldflags", "-s -w", "-o", out.absolutePath, "."
            ).directory(warpRoot).redirectErrorStream(true).apply {
                environment().putAll(mapOf(
                    "CGO_ENABLED" to "1", "GOOS" to "android", "GOARCH" to target.first, "GOARM" to "7", "CC" to cc.absolutePath
                ))
            }.start()
            val log = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "WARP helper build failed for $abi:\n$log" }
        }
    }
}

// Declared here, not in app/build.gradle.kts, so upstream dependency changes do not conflict with it.
dependencies { add("implementation", "androidx.webkit:webkit:1.14.0") } // WebView proxy override

tasks.named("preBuild") { dependsOn(warpBuildTasks) }
