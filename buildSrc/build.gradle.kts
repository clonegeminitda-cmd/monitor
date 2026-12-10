plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
}

dependencies {
    // apksig: Google's APK signing library (published on Maven Central).
    implementation("com.android.tools.build:apksig:2.3.0")
    // ASM: post-compile check that no invokedynamic reaches the dexer (dx cannot desugar it).
    implementation("org.ow2.asm:asm:9.8")
}
