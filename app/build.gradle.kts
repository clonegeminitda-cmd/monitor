import opm.build.ApkPackager
import opm.build.ArscEncoder
import opm.build.AxmlEncoder
import opm.build.IconGenerator
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import java.net.URLClassLoader

plugins {
    kotlin("jvm")
}

// ---------------------------------------------------------------------------------------------
// This project is built WITHOUT the Android Gradle Plugin: the build environment cannot reach
// Google's Maven repository / SDK host. The Android toolchain is reproduced from artifacts on
// Maven Central (see README_VI.md, "Cách build"):
//   * android.jar      -> org.robolectric:android-all (API 36 framework classes, compileOnly)
//   * dexer            -> com.jakewharton.android.repackaged:dalvik-dx
//   * manifest/res     -> buildSrc AxmlEncoder / ArscEncoder (binary XML + resources.arsc)
//   * signing          -> com.android.tools.build:apksig (APK Signature Scheme v2; minSdk 30 needs no v1)
// ---------------------------------------------------------------------------------------------

val appId = "com.opmonitor.performance"
val minSdk = 30
val versionCode = 34
val versionName = "1.0.33"

val androidJar: Configuration by configurations.creating
val dx: Configuration by configurations.creating
val robolectricSdk: Configuration by configurations.creating { isTransitive = false }
// Android 11 only (1.0.27): the platform cannot export TLS keying material before Android 12, which
// wireless-debugging pairing needs, so the app carries Conscrypt (classes + native library), like Shizuku.
val conscryptAar: Configuration by configurations.creating { isTransitive = false }
val conscryptDir = layout.buildDirectory.dir("conscrypt")
val conscryptAbis = listOf("arm64-v8a", "armeabi-v7a")
val conscryptExtract by tasks.registering(Sync::class) {
    from(conscryptAar.elements.map { els -> els.map { zipTree(it) } })
    include("classes.jar"); conscryptAbis.forEach { include("jni/$it/*.so") }
    into(conscryptDir)
}
val conscryptClasses = files(conscryptDir.map { it.file("classes.jar") }).builtBy(conscryptExtract)

// Compile against framework classes only (android-all also bundles a Kotlin stdlib and other
// implementation libraries that must not leak onto the compile classpath).
val androidStub by tasks.registering(Jar::class) {
    from(androidJar.elements.map { els -> els.map { zipTree(it) } })
    include("android/**", "dalvik/**", "org/json/**", "org/xmlpull/**")
    archiveFileName.set("android-api36-stub.jar")
    destinationDirectory.set(layout.buildDirectory.dir("android-stub"))
}
val androidStubJar = androidStub.map { it.archiveFile }

dependencies {
    compileOnly(files(androidStubJar))
    conscryptAar("org.conscrypt:conscrypt-android:2.5.3@aar")
    // compileOnly: unit tests run on the JVM with conscrypt-openjdk-uber (same API); the Android classes go into the dex below
    compileOnly(conscryptClasses)
    // -Popm.auditApi=11-robolectric-6757853 compiles against Android 11 to list every newer API the code touches (audit only)
    androidJar("org.robolectric:android-all:" + (findProperty("opm.auditApi") ?: "16-robolectric-13921718"))
    dx("com.jakewharton.android.repackaged:dalvik-dx:16.0.1")
    testImplementation("junit:junit:4.13.2")
    // UI/database smoke tests run on Robolectric (JVM implementation of the Android framework).
    testCompileOnly(files(androidStubJar))
    testRuntimeOnly(files(androidStubJar))
    testImplementation("org.conscrypt:conscrypt-openjdk-uber:2.5.2") // Android's TLS stack, for ADB TLS tests
    testImplementation("org.robolectric:robolectric:4.16") { exclude(group = "androidx.test"); exclude(group = "androidx.test.espresso") }
    robolectricSdk("org.robolectric:android-all-instrumented:16-robolectric-13921718-i7")
}

kotlin {
    compilerOptions {
        // ART cannot run LambdaMetafactory/StringConcatFactory bootstraps and dx does not desugar
        // them, so every lambda / SAM conversion / string concatenation is compiled to plain classes.
        jvmTarget.set(JvmTarget.JVM_1_8)
        freeCompilerArgs.addAll(
            "-Xlambdas=class", "-Xsam-conversions=class", "-Xstring-concat=inline",
            "-Xjdk-release=1.8", "-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions",
        )
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

val robolectricDeps by tasks.registering(Sync::class) {
    from(robolectricSdk)
    into(layout.buildDirectory.dir("robolectric-deps"))
}

tasks.test {
    useJUnit()
    dependsOn(robolectricDeps)
    // Conscrypt (used by the ADB TLS tests) reflects into java.net on modern JDKs.
    jvmArgs("--add-opens", "java.base/java.net=ALL-UNNAMED")
    // Offline: Robolectric uses the framework jar resolved by Gradle instead of downloading it.
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-deps").get().asFile.absolutePath)
    systemProperty("robolectric.logging.enabled", "false")
    testLogging { events("failed"); showStandardStreams = (project.findProperty("opm.testOut") == "1"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

val dexDir = layout.buildDirectory.dir("dex")
val libClassesDir = layout.buildDirectory.dir("libclasses")

val extractLibClasses by tasks.registering(Sync::class) {
    from(configurations.runtimeClasspath.map { cp -> cp.map { zipTree(it) } })
    from(conscryptClasses.elements.map { els -> els.map { zipTree(it) } })
    include("**/*.class")
    exclude("META-INF/**", "module-info.class")
    into(libClassesDir)
    doLast {
        val stripped = opm.build.IndyStripper.strip(libClassesDir.get().asFile)
        logger.lifecycle("Stubbed ${stripped.size} stdlib methods that use invokedynamic: " + stripped.joinToString { it.substringBefore('(') })
    }
}

val dexApp by tasks.registering(JavaExec::class) {
    dependsOn(tasks.named("classes"), extractLibClasses)
    val classesDirs = sourceSets.main.get().output.classesDirs
    inputs.files(classesDirs, libClassesDir)
    outputs.dir(dexDir)
    classpath = dx
    mainClass.set("com.android.dx.command.Main")
    doFirst {
        val problems = opm.build.BytecodeGuard.check(classesDirs.files)
        check(problems.isEmpty()) { "Bytecode not dex-safe:\n" + problems.joinToString("\n") }
        dexDir.get().asFile.mkdirs()
    }
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("--dex", "--min-sdk-version=26", "--multi-dex",
            "--output=" + dexDir.get().asFile.absolutePath) +
            classesDirs.files.filter { it.exists() }.map { it.absolutePath } +
            libClassesDir.get().asFile.absolutePath
    })
}

val apkOut = layout.buildDirectory.file("outputs/OnePlus_Performance_Monitor.apk")

val packageApk by tasks.registering {
    dependsOn(dexApp, conscryptExtract)
    inputs.dir(conscryptDir)
    val manifest = file("src/main/AndroidManifest.xml")
    val assetsDir = file("src/main/assets")
    inputs.file(manifest)
    if (assetsDir.exists()) inputs.dir(assetsDir)
    inputs.dir(dexDir)
    outputs.file(apkOut)
    doLast {
        // the manifest is encoded as written: keep its version in step with the values above
        val text = manifest.readText()
        check(text.contains("android:versionCode=\"$versionCode\"") && text.contains("android:versionName=\"$versionName\"")) {
            "AndroidManifest.xml version differs from versionCode $versionCode / versionName $versionName"
        }
        val loader = URLClassLoader(androidJar.files.map { it.toURI().toURL() }.toTypedArray(), null)
        fun constant(cls: String, name: String): Int? =
            runCatching { loader.loadClass(cls).getField(name).getInt(null) }.getOrNull()

        val launcherPng = IconGenerator.launcher()
        val notifPng = IconGenerator.notification()
        val arsc = ArscEncoder.encode(appId, listOf(
            "ic_launcher" to "res/drawable/ic_launcher.png",
            "ic_stat" to "res/drawable/ic_stat.png",
        ))
        check(arsc.ids == mapOf("drawable/ic_launcher" to 0x7f010000, "drawable/ic_stat" to 0x7f010001)) {
            "resources.arsc ids changed: update app/src/main/kotlin/com/opmonitor/performance/R.kt"
        }
        val axml = AxmlEncoder(
            frameworkAttr = { constant("android.R\$attr", it) },
            frameworkStyle = { constant("android.R\$style", it) },
            appResources = arsc.ids,
        ).encode(manifest)

        val entries = ArrayList<ApkPackager.Entry>()
        entries += ApkPackager.Entry("AndroidManifest.xml", axml, compress = true)
        dexDir.get().asFile.listFiles { f -> f.name.endsWith(".dex") }!!.sortedBy { it.name }.forEach {
            entries += ApkPackager.Entry(it.name, it.readBytes(), compress = true)
        }
        for (abi in conscryptAbis) conscryptDir.get().dir("jni/$abi").asFile.listFiles { f -> f.name.endsWith(".so") }!!.sortedBy { it.name }.forEach {
            // compressed: the installer extracts native libraries (extractNativeLibs is not turned off in the manifest)
            entries += ApkPackager.Entry("lib/$abi/${it.name}", it.readBytes(), compress = true)
        }
        entries += ApkPackager.Entry("resources.arsc", arsc.bytes, compress = false)
        entries += ApkPackager.Entry("res/drawable/ic_launcher.png", launcherPng, compress = false)
        entries += ApkPackager.Entry("res/drawable/ic_stat.png", notifPng, compress = false)
        if (assetsDir.exists()) {
            assetsDir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                val rel = f.relativeTo(assetsDir).invariantSeparatorsPath
                entries += ApkPackager.Entry("assets/$rel", f.readBytes(), compress = false)
            }
        }

        val unsigned = layout.buildDirectory.file("intermediates/unsigned.apk").get().asFile
        ApkPackager.writeUnsigned(entries, unsigned)
        val unalignedProblems = ApkPackager.alignmentProblems(unsigned)
        check(unalignedProblems.isEmpty()) { unalignedProblems.joinToString() }

        val ksPath = (findProperty("opm.keystore") as String?) ?: System.getenv("OPM_KEYSTORE")
            ?: error("Set -Popm.keystore=<path to PKCS12 keystore> (or OPM_KEYSTORE)")
        val ksPass = (findProperty("opm.keystorePassword") as String?) ?: System.getenv("OPM_KEYSTORE_PASSWORD")
            ?: error("Set -Popm.keystorePassword=<password> (or OPM_KEYSTORE_PASSWORD)")
        val (key, cert) = ApkPackager.loadKey(file(ksPath), ksPass, "opm")
        val signed = apkOut.get().asFile
        ApkPackager.sign(unsigned, signed, key, cert, minSdk)
        val problems = ApkPackager.verify(signed, minSdk)
        check(problems.isEmpty()) { "APK verification failed: " + problems.joinToString() }
        logger.lifecycle("Signed + verified APK: ${signed.absolutePath} (${signed.length()} bytes)")
    }
}
