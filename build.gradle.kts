import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

plugins {
    kotlin("jvm") version "2.2.10"
    kotlin("plugin.serialization") version "2.2.10"
    kotlin("plugin.compose") version "2.2.10"          // Compose compiler (matches Kotlin)
    id("org.jetbrains.compose") version "1.11.1"       // Compose Multiplatform + native packaging
}

kotlin {
    jvmToolchain(17)
}

// --- macOS signing + notarization, opt-in via environment (nothing secret is committed) ---
// Set MACOS_SIGN_IDENTITY plus the three NOTARIZATION_* vars, then `./gradlew notarizeDmg` builds a
// signed, stapled, Gatekeeper-clean .dmg. With them unset (contributors, CI, the Linux .deb),
// `packageDmg` builds an unsigned .dmg exactly as before.
val macSignIdentity: String? = System.getenv("MACOS_SIGN_IDENTITY")
val notaryAppleId = providers.environmentVariable("NOTARIZATION_APPLE_ID")
val notaryPassword = providers.environmentVariable("NOTARIZATION_PASSWORD")
val notaryTeamId = providers.environmentVariable("NOTARIZATION_TEAM_ID")

// RelayPony Desktop is not a rewrite: it compiles the Android app's protocol core straight from a
// RelayPonyAndroid checkout (crypto, transport and session, plus the AgePony age core and the
// PonyDirect WAN transport that Android pins as its own submodules). One source of truth, so the
// desktop can't drift from the phones. Only src/main/kotlin/com/relaypony/desktop is desktop-specific.
//
// The pinned RelayPonyAndroid submodule is the default, which is what CI and release builds use.
// To build against another checkout (a sibling with unpushed work):
//     ./gradlew -Prelaypony.androidDir=/path/to/RelayPonyAndroid run
// or set RELAYPONY_ANDROID_DIR. NsdDiscovery is Android-only (jmdns replaces it here).
val androidDir: File = run {
    val override = providers.gradleProperty("relaypony.androidDir").orNull
        ?: System.getenv("RELAYPONY_ANDROID_DIR")?.takeIf { it.isNotBlank() }
    val dir = if (override != null) file(override.replaceFirst("~", System.getProperty("user.home"))) else file("RelayPonyAndroid")
    if (!dir.resolve("session/src/main/kotlin").isDirectory) {
        throw GradleException(
            "RelayPonyAndroid not found at ${dir.path}. Run git submodule update --init --recursive, " +
                "or point -Prelaypony.androidDir at a RelayPonyAndroid checkout."
        )
    }
    if (override != null) logger.warn("RelayPony Desktop: compiling the Android core from ${dir.canonicalPath}, not the pinned submodule.")
    dir
}

sourceSets {
    main {
        kotlin {
            srcDir(androidDir.resolve("AgePonyAndroid/agepony-core/src/main/kotlin"))
            srcDir(androidDir.resolve("PonyDirect-Kotlin/ponydirect/src/main/kotlin"))
            srcDir(androidDir.resolve("crypto/src/main/kotlin"))
            srcDir(androidDir.resolve("transport/src/main/kotlin"))
            srcDir(androidDir.resolve("session/src/main/kotlin"))
            // Word codes: only WordCodePairing from the Android pake module. Its UniFFI bindings are
            // gitignored there (scripts/build-pake.sh makes them), so desktop generates its own below.
            srcDir(androidDir.resolve("pake/src/main/kotlin/com"))
            srcDir(layout.buildDirectory.dir("pake-kotlin"))
            exclude("**/NsdDiscovery.kt")
        }
        resources.srcDir(layout.buildDirectory.dir("pake-resources"))
        resources.srcDir(layout.buildDirectory.dir("android-strings"))
    }
}

// ---- Word-code pairing's Rust core (RelayPonyPake, pinned inside RelayPonyAndroid) ----
// Built for the OS doing the build and packed into the jar under JNA's platform folder
// (darwin-aarch64, linux-x86-64, win32-x86-64, ...), where the UniFFI bindings find it at run time.
// Each installer is built on its own OS, so each carries its own library. The toolchain is pinned by
// the crate's rust-toolchain.toml; paths are remapped so two machines produce the same bytes.
val pakeDir: File = androidDir.resolve("RelayPonyPake")
val hostOs = System.getProperty("os.name").lowercase()
val hostArch = when (val a = System.getProperty("os.arch").lowercase()) {
    "aarch64", "arm64" -> "aarch64"
    "amd64", "x86_64" -> "x86-64"
    else -> a
}
val jnaPrefix = when {
    hostOs.contains("mac") -> "darwin-$hostArch"
    hostOs.contains("win") -> "win32-$hostArch"
    else -> "linux-$hostArch"
}
val pakeLibName = when {
    hostOs.contains("mac") -> "librelaypony_pake_ffi.dylib"
    hostOs.contains("win") -> "relaypony_pake_ffi.dll"
    else -> "librelaypony_pake_ffi.so"
}
val pakeTargetDir: File = layout.buildDirectory.dir("pake-target").get().asFile
val pakeOutDir: File = layout.buildDirectory.dir("pake-resources/$jnaPrefix").get().asFile
val cargoBin = (System.getenv("CARGO_HOME") ?: "${System.getProperty("user.home")}/.cargo") + "/bin"
// #4: rustup's cargo by its full path when it is installed. Exec looks the command up on Gradle's own
// PATH, not the PATH set below, so a MacPorts or Homebrew cargo earlier in PATH ran the build while
// rustup's rustc shim built part of it with the toolchain pinned in RelayPonyPake, and the two
// compilers' crates would not link. Plain "cargo" when there is no rustup.
val cargoExe: String = File(cargoBin, if (hostOs.contains("win")) "cargo.exe" else "cargo")
    .let { if (it.isFile) it.path else "cargo" }

val buildPake = tasks.register<Exec>("buildPake") {
    description = "Builds RelayPonyPake's pake-ffi for this OS and stages it for JNA."
    if (!pakeDir.resolve("crates/pake-ffi").isDirectory) {
        throw GradleException("RelayPonyPake not found in ${pakeDir.path}. Run git submodule update --init --recursive.")
    }
    workingDir = pakeDir
    commandLine(cargoExe, "build", "--release", "--locked", "-p", "pake-ffi", "--target-dir", pakeTargetDir.path)
    environment("PATH", cargoBin + File.pathSeparator + (System.getenv("PATH") ?: ""))
    environment(
        "RUSTFLAGS",
        "--remap-path-prefix=${pakeDir.canonicalPath}=/relaypony-pake --remap-path-prefix=${System.getProperty("user.home")}=/home",
    )
    outputs.file(pakeOutDir.resolve(pakeLibName))
    outputs.upToDateWhen { false }                                       // cargo decides what is stale
    doLast {
        val built = pakeTargetDir.resolve("release/$pakeLibName")
        if (!built.isFile) throw GradleException("cargo finished but ${built.path} is missing")
        pakeOutDir.mkdirs()
        Files.copy(built.toPath(), pakeOutDir.resolve(pakeLibName).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
// UniFFI Kotlin bindings for pake-ffi. uniffi-bindgen reads metadata the release profile strips, so
// they come from a host debug build of the same crate, as in Android's scripts/build-pake.sh.
val pakeKotlinDir: File = layout.buildDirectory.dir("pake-kotlin").get().asFile
val pakeRustFlags =
    "--remap-path-prefix=${pakeDir.canonicalPath}=/relaypony-pake --remap-path-prefix=${System.getProperty("user.home")}=/home"
val pakeHostDebug = tasks.register<Exec>("pakeHostDebug") {
    description = "Builds a debug pake-ffi for this OS, for uniffi-bindgen to read."
    workingDir = pakeDir
    commandLine(cargoExe, "build", "--locked", "-p", "pake-ffi", "--target-dir", pakeTargetDir.path)
    environment("PATH", cargoBin + File.pathSeparator + (System.getenv("PATH") ?: ""))
    environment("RUSTFLAGS", pakeRustFlags)
    outputs.upToDateWhen { false }
}
val pakeBindings = tasks.register<Exec>("pakeBindings") {
    description = "Generates the UniFFI Kotlin bindings for pake-ffi into build/pake-kotlin."
    dependsOn(pakeHostDebug)
    workingDir = pakeDir
    commandLine(
        cargoExe, "run", "-q", "--locked", "-p", "pake-ffi", "--features", "cli", "--bin", "uniffi-bindgen",
        "--target-dir", pakeTargetDir.path, "--",
        "generate", "--library", pakeTargetDir.resolve("debug/$pakeLibName").path,
        "--language", "kotlin", "--no-format", "--out-dir", pakeKotlinDir.path,
    )
    environment("PATH", cargoBin + File.pathSeparator + (System.getenv("PATH") ?: ""))
    environment("RUSTFLAGS", pakeRustFlags)
    outputs.dir(pakeKotlinDir)
    outputs.upToDateWhen { false }
    doFirst { pakeKotlinDir.deleteRecursively(); pakeKotlinDir.mkdirs() }
    doLast {
        val kt = pakeKotlinDir.resolve("uniffi/relaypony_pake_ffi/relaypony_pake_ffi.kt")
        if (!kt.isFile) throw GradleException("uniffi-bindgen finished but ${kt.path} is missing")
    }
}
tasks.named("compileKotlin") { dependsOn(pakeBindings) }

// The Android app's translated strings, read at run time underneath the desktop's own (see I18n.kt).
val copyAndroidStrings = tasks.register<Sync>("copyAndroidStrings") {
    from(androidDir.resolve("app/src/main/res")) { include("values*/strings.xml") }
    into(layout.buildDirectory.dir("android-strings/strings/android"))
}
tasks.named("processResources") { dependsOn(buildPake, copyAndroidStrings) }

dependencies {
    implementation(compose.desktop.currentOs)                          // Compose runtime + Skiko for this OS
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")             // agepony-core's crypto engine
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.json:json:20240303")                           // org.json, which Android ships built in
    implementation("net.java.dev.jna:jna:5.19.1")                      // loads the word-code Rust core (UniFFI)
    implementation("org.jmdns:jmdns:3.5.9")                            // desktop mDNS (replaces Android NsdManager)
    implementation("com.google.zxing:core:3.5.3")                      // render the pairing QR
    runtimeOnly("org.slf4j:slf4j-nop:2.0.13")                          // silence jmdns' SLF4J notice
}

// One binary, two faces: no args opens the GUI (`./gradlew run`), args run the CLI (send/receive/…).
// Native installers: `./gradlew packageDmg` / `notarizeDmg` (macOS) / `packageDeb` (Linux), `packageMsi` (Windows).
compose.desktop {
    application {
        mainClass = "com.relaypony.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Deb, TargetFormat.Msi)
            packageName = "RelayPony"
            packageVersion = "5.0.2"
            description = "Encrypted, direct device-to-device file transfer"
            vendor = "NorseHorse"
            copyright = "Copyright 2026 NorseHorse"
            macOS {
                iconFile.set(project.file("packaging/relaypony.icns"))
                bundleID = "app.relaypony.desktop"
                if (!macSignIdentity.isNullOrBlank()) {
                    signing {
                        sign.set(true)
                        identity.set(macSignIdentity)
                    }
                    notarization {
                        appleID.set(notaryAppleId)
                        password.set(notaryPassword)
                    }
                }
            }
            linux {
                iconFile.set(project.file("packaging/relaypony.png"))
                packageName = "relaypony"                              // lowercase for the .deb package id
            }
            windows {
                iconFile.set(project.file("packaging/relaypony.ico"))
                menu = true                                            // Start-menu entry…
                menuGroup = "RelayPony"                                // …grouped under RelayPony
                shortcut = true                                        // and a desktop shortcut
                dirChooser = true                                      // let the user choose the install dir
                // Fixed identity so each new .msi upgrades the previous install in place.
                upgradeUuid = "caae62d9-7cda-4fac-b915-4a407c459e1a"
            }
        }
    }
}

/**
 * Faster startup (#7). Most of a launch goes on finding, reading and checking several thousand
 * classes. Java can load them from an archive prepared beforehand, which about halves the time to a
 * usable window. This runs the finished app once with an empty profile, archives the classes that
 * launch used beside its jars, and points both programs at the archive.
 *
 * Java ignores an archive whose jars have moved or changed, and an installer or a zip does both to
 * them. Two things get around that, both checked by smoke-test.ps1 on an installed copy:
 * - Paths. JDK 19 and later match the jars by name, but still look each one up where it was when the
 *   archive was made. So the archive is made with paths relative to the app's folder. They are found
 *   when the app starts in its own folder, as its shortcuts and a double-click do. Started from
 *   anywhere else (a terminal, mostly) it runs without the archive.
 * - Dates. They are only compared when the archive has one, so [clearJarDates] takes them out. A
 *   jar's size is still compared, and the archive is always replaced together with the jars.
 * With an older JDK, or if the run fails, the app is built without the archive: it starts slower
 * and is otherwise the same.
 */
fun addStartupArchive(image: File) {
    val runtime = image.resolve("runtime/release").readLines().firstOrNull { it.startsWith("JAVA_VERSION=") }.orEmpty()
    val major = Regex("""\d+""").find(runtime)?.value?.toInt() ?: 0
    // On CI, where the released files come from, a missing archive stops the build instead.
    fun without(why: String) {
        val message = "RelayPony: no startup archive. $why"
        if (System.getenv("CI") != null) throw GradleException(message)
        logger.warn(message)
    }
    if (major < 19) {
        without("It needs Gradle to run on JDK 19 or newer, and this is $runtime.")
        return
    }
    val app = image.resolve("app")
    val archive = app.resolve("relaypony.jsa")
    val work = Files.createTempDirectory("relaypony-startup").toFile()
    val jars = app.listFiles().orEmpty().filter { it.name.endsWith(".jar") }
    val cfgs = listOf("RelayPony.cfg", "relaypony-cli.cfg").map { app.resolve(it) }.associateWith { it.readText() }
    val mainCfg = cfgs.keys.first()
    val jarDate = System.currentTimeMillis() / 1000 * 1000
    try {
        // One known whole second for all of them, so the dates can be found in the archive.
        jars.forEach { if (!it.setLastModified(jarDate)) throw GradleException("can't set the date of ${it.path}") }
        val classpath = "app.classpath=\$APPDIR"
        if (classpath !in cfgs.getValue(mainCfg)) throw GradleException("no $classpath in ${mainCfg.path}")
        mainCfg.writeText(cfgs.getValue(mainCfg).replace(classpath, "app.classpath=app"))
        work.resolve("relaypony").mkdirs()
        work.resolve("relaypony/settings.properties").writeText("onboarded=true\nlan_only=true\n")
        val log = work.resolve("run.log")
        val run = ProcessBuilder(image.resolve("RelayPony.exe").path).directory(image).redirectErrorStream(true).redirectOutput(log).apply {
            environment()["APPDATA"] = work.path
            environment()["RELAYPONY_EXIT_WHEN_DRAWN"] = "1"
            environment()["RELAYPONY_PORT"] = "0"
            environment()["JAVA_TOOL_OPTIONS"] = "\"-XX:ArchiveClassesAtExit=${archive.path}\""
        }.start()
        if (!run.waitFor(3, TimeUnit.MINUTES)) run.destroyForcibly().waitFor()
        if (!archive.isFile) {
            without("The app's own run ended with ${run.exitValue()} and said:\n${log.readText()}")
            return
        }
        archive.setWritable(true)
        clearJarDates(archive, jars, jarDate)
        cfgs.forEach { (cfg, text) ->
            val section = "[JavaOptions]"
            if (section !in text) throw GradleException("no $section in ${cfg.path}")
            // Not using the archive is no error, and Java would report it on stdout, in a script's input.
            cfg.writeText(text.replaceFirst(section, listOf(
                section,
                "java-options=-XX:SharedArchiveFile=\$APPDIR/${archive.name}",
                "java-options=-Xlog:disable",
                "java-options=-Xlog:all=error:stderr",
            ).joinToString(System.lineSeparator())))
        }
        logger.lifecycle("RelayPony: startup archive written, ${archive.length() / (1 shl 20)} MB")
    } finally {
        if ("app.classpath=app" in mainCfg.readText()) mainCfg.writeText(cfgs.getValue(mainCfg))
        work.deleteRecursively()
    }
}

/**
 * Sets the jar dates in a class archive to zero, which Java reads as "not recorded". Dating the jars
 * themselves zero does that on Linux, but Windows can't give a file that date. The archive lists
 * each jar as its date and then its size, eight bytes each: seconds since 1970, or on Windows the
 * file time as Windows keeps it. Both are known here, and the build stops if a jar isn't found.
 */
fun clearJarDates(archive: File, jars: List<File>, jarDate: Long) {
    val recorded = if (hostOs.startsWith("windows")) (jarDate + 11_644_473_600_000L) * 10_000L else jarDate / 1000
    val missing = jars.groupingBy { it.length() }.eachCount().toMutableMap()
    val data = ByteBuffer.wrap(archive.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    for (at in 0..data.limit() - 16 step 8) {
        if (data.getLong(at) != recorded) continue
        val left = missing[data.getLong(at + 8)] ?: continue
        data.putLong(at, 0L)
        missing[data.getLong(at + 8)] = left - 1
    }
    if (missing.values.any { it != 0 }) throw GradleException("the startup archive doesn't list the jars as expected: $missing")
    archive.writeBytes(data.array())
}

// Windows: a second, console program for the command line (#8). RelayPony.exe is a windowed program,
// so a terminal shows none of its output; turning its console on would open a terminal window with
// the app. Same runtime, jars and main class, so relaypony-cli.exe adds only a small launcher.
//
// jpackage 17 gives every launcher it knows of a Start menu entry and a desktop shortcut, and has no
// setting against it. So the .msi is built from the finished app image, with the console launcher
// taken off the image's own list: the file is still installed, without the shortcuts.
if (hostOs.startsWith("windows")) {
    // jlink leaves out the archive of Java's own classes, which the app's archive builds on.
    tasks.withType<AbstractJLinkTask>().configureEach {
        doLast {
            val home = destinationDir.get().asFile
            val java = home.resolve("bin/java.exe")          // stripped from the image, borrowed for the dump
            File(javaHome.get(), "bin/java.exe").copyTo(java, overwrite = true)
            try {
                val code = ProcessBuilder(java.path, "-Xshare:dump").redirectErrorStream(true)
                    .redirectOutput(temporaryDir.resolve("base-archive.log")).start().waitFor()
                if (code != 0) throw GradleException("java -Xshare:dump failed, see ${temporaryDir.resolve("base-archive.log")}")
                home.resolve("lib/server").walk().plus(home.resolve("bin/server").walk())
                    .filter { it.name.endsWith(".jsa") }.forEach { it.setWritable(true) }
            } finally {
                java.delete()
            }
        }
    }
    val appImageDir = layout.buildDirectory.dir("compose/binaries/main/app/RelayPony")
    val cliLauncher = file("packaging/windows/relaypony-cli.properties")
    tasks.withType<AbstractJPackageTask>().configureEach {
        when (name) {
            "createDistributable" -> {
                inputs.file(cliLauncher)
                // This goes into an argument file, where a backslash in quotes is an escape.
                freeArgs.addAll("--add-launcher", "\"relaypony-cli=${cliLauncher.invariantSeparatorsPath}\"")
                doLast {
                    val list = appImageDir.get().file("app/.jpackage.xml").asFile
                    // JDK 17 writes the name as text, later ones as an attribute.
                    val entry = Regex("""\s*<add-launcher(>relaypony-cli</add-launcher>|\s[^>]*name="relaypony-cli"[^>]*(/>|>\s*</add-launcher>))""")
                    val before = list.readText()
                    if (!entry.containsMatchIn(before)) throw GradleException("relaypony-cli is not listed in ${list.path}")
                    list.writeText(before.replace(entry, ""))
                    addStartupArchive(appImageDir.get().asFile)
                }
            }
            "packageMsi" -> {
                dependsOn("createDistributable")
                appImage.set(appImageDir)
                // Left there by the portable zip step. An installed copy must never be portable.
                doFirst { appImageDir.get().file("portable.txt").asFile.delete() }
            }
        }
    }
}

// Keep the CLI's interactive stdin on `./gradlew run` (defensive: no-op if run isn't a JavaExec here).
tasks.matching { it.name == "run" }.configureEach {
    (this as? JavaExec)?.standardInput = System.`in`
}
