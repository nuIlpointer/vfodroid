import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
}

val appVersionName = "1.0.0"
val sharedRoot = rootProject.file("app/src")
val nativeDir = rootProject.file("native")

kotlin {
    jvmToolchain(17)
}

sourceSets {
    main {
        // UI・コントローラ・チューナー制御は Android 版と同じソースを使う。
        // Android 専用の実装は *.android.kt に分けてあり、対応する Windows 版が src/main/kotlin にある
        kotlin.srcDir(sharedRoot.resolve("main/java"))
        kotlin.exclude("**/*.android.kt")
    }
    test {
        kotlin.srcDir(sharedRoot.resolve("test/java"))
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

val cargoBuild by tasks.registering(Exec::class) {
    description = "Rust エンジンを bandscope_engine.dll としてビルドする"
    workingDir = nativeDir
    val rustupCargo = File(System.getProperty("user.home"), ".cargo/bin/cargo.exe")
    val cargo = if (rustupCargo.exists()) rustupCargo.path else "cargo"
    commandLine(cargo, "build", "--release", "--locked", "-p", "bandscope-engine")
    inputs.files(
        fileTree(nativeDir) {
            exclude("target/**")
        },
    )
    outputs.file(nativeDir.resolve("target/release/bandscope_engine.dll"))
}

val appResources = layout.buildDirectory.dir("appResources")

val syncAppResources by tasks.registering(Sync::class) {
    into(appResources)
    from(cargoBuild) { into("windows-x64") }
    from(rootProject.files("LICENSE", "THIRD_PARTY_LICENSES.md")) { into("common") }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(syncAppResources) }

tasks.test {
    dependsOn(cargoBuild)
    // 共有テストはリポジトリのルートからの相対パスでリソースを探す
    workingDir = rootProject.projectDir
    systemProperty("vfodroid.native.dir", nativeDir.resolve("target/release").path)
}

compose.desktop {
    application {
        mainClass = "com.bandscope.sdr.desktop.MainKt"
        jvmArgs("-Xmx1g", "-Dfile.encoding=UTF-8")

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "VfoDroid"
            packageVersion = appVersionName
            description = "VfoDroid RTL-SDR receiver"
            vendor = "VfoDroid"
            licenseFile.set(rootProject.file("LICENSE"))
            appResourcesRootDir.set(appResources)
            windows {
                iconFile.set(project.file("icons/vfodroid.ico"))
                menuGroup = "VfoDroid"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6B0F5C1E-6C0A-4B0B-9C39-5B7A3E1D2F64"
            }
        }
    }
}
