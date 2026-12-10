plugins {
    id("buildsrc.convention.kotlin-jvm")
    alias(libs.plugins.kotlinPluginSerialization)
    application
    alias(libs.plugins.shadow)
}

group = "club.camwork"
version = providers.gradleProperty("releaseVersion")
    .orElse(providers.environmentVariable("APP_VERSION"))
    .orElse("dev")
    .get()

application {
    mainClass.set("com.github.ahatem.qtranslate.app.MainKt")
}

repositories {
    mavenCentral()
    google()
    maven("https://s01.oss.sonatype.org/content/repositories/snapshots")
    maven("https://central.sonatype.com/repository/maven-snapshots/")
    maven("https://jitpack.io")
}

dependencies {
    // Modules
    implementation(project(":api"))
    implementation(project(":core"))
    implementation(project(":ui-swing"))

    // Bundled plugins are distributed as thin JARs. Keep their shared runtime
    // dependencies in the host while external plugins remain self-contained.
    runtimeOnly(project(":plugins:common"))
    runtimeOnly(libs.jsoup)
    runtimeOnly(libs.java.diff.utils)

    // Coroutines — needed for runBlocking in Main.kt and AppScope
    implementation(libs.kotlinxCoroutines)

    // Serialization — used in buildDependencies for the shared Json instance
    implementation(libs.kotlinxSerialization)

    // Ktor — shared HttpClient created here and injected into Updater
    implementation(libs.bundles.ktor)

    // JLayer — MP3 decoding library for JLayerAudioPlayer
    implementation(libs.jlayer)

    // FlatLaf — referenced directly in AppUiSetup (FlatLaf, FontUtils).
    // Also a transitive dep via :ui-swing, but needed here for compilation.
    implementation(libs.bundles.flatlaf)

    // Logging — SLF4J API + Logback backend
    // SLF4J is the facade; Logback does the actual writing.
    // The :api module's Logger interface bridges to SLF4J here in :app.
    implementation(libs.slf4j.api)
    implementation(libs.logback.classic)

    // Tests
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinxCoroutinesTest)
}

tasks.shadowJar {
    // Выходной JAR с отдельным именем, чтобы не смешиваться с исходным приложением.
    archiveBaseName.set("CamWork-Translate")
    archiveClassifier.set("")
    archiveVersion.set("")

    manifest {
        attributes["Main-Class"] = "com.github.ahatem.qtranslate.app.MainKt"
    }

    // Exclude duplicate META-INF files that Shadow picks up from dependencies
    mergeServiceFiles()
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

val bundledPluginProjects = rootProject.subprojects.filter {
    it.path.startsWith(":plugins:") && it.path != ":plugins:common"
}
val bundledPluginTrustDirectory = layout.buildDirectory.dir("generated/bundled-plugin-trust")
val bundledPluginTrustManifest = bundledPluginTrustDirectory.map {
    it.file("META-INF/camwork/bundled-plugins.sha256")
}
val generateBundledPluginTrustManifest by tasks.registering(GenerateBundledPluginTrustManifestTask::class) {
    group = "build"
    description = "Формирует встроенный SHA-256 allowlist штатных плагинов CamWork."
    dependsOn(bundledPluginProjects.map { "${it.path}:jar" })
    pluginJars.from(bundledPluginProjects.map { it.tasks.named<Jar>("jar").flatMap(Jar::getArchiveFile) })
    pluginIdsByArchiveName.set(
        bundledPluginProjects.associate { pluginProject ->
            val manifestFile = pluginProject.file("src/main/resources/plugin.json")
            val pluginId = groovy.json.JsonSlurper().parse(manifestFile).let { parsed ->
                @Suppress("UNCHECKED_CAST")
                (parsed as Map<String, Any?>).getValue("id") as String
            }
            pluginProject.tasks.named<Jar>("jar").get().archiveFileName.get() to pluginId
        }
    )
    outputFile.set(bundledPluginTrustManifest)
}

sourceSets.main {
    resources.srcDir(bundledPluginTrustDirectory)
}
tasks.processResources {
    dependsOn(generateBundledPluginTrustManifest)
}

val manualQaPluginProjects = bundledPluginProjects
val manualQaDirectory = layout.buildDirectory.dir("manual-qa")
val externalPluginsDirectory = providers.gradleProperty("pluginsDir")
    .orElse(rootProject.layout.projectDirectory.dir("plugins").asFile.absolutePath)

val prepareManualQaPlugins by tasks.registering(Sync::class) {
    group = "application"
    description = "Builds bundled plugins and stages them with external plugin JARs for manual QA."
    dependsOn(manualQaPluginProjects.map { "${it.path}:jar" })
    into(manualQaDirectory.map { it.dir("app-data/plugins") })

    manualQaPluginProjects.forEach { pluginProject ->
        // The name is read now, at configuration time, rather than inside rename. A lambda that
        // reads pluginProject.name runs during execution and so holds on to the Project itself,
        // which the configuration cache cannot serialize — that made this task fail the build
        // before it ever launched the app.
        val stagedName = "${pluginProject.name}-plugin.jar"
        from(pluginProject.tasks.named<Jar>("jar").flatMap { it.archiveFile }) {
            rename { stagedName }
        }
    }
    from(externalPluginsDirectory) {
        include("*.jar")
    }
}

/**
 * Stages the language files and themes beside the plugins.
 *
 * The app reads both from its data directory, which for manual QA is `build/manual-qa/app-data`.
 * Only plugins were being staged, so the directories existed — `LocalizationManager` creates them
 * — and were empty. The interface-language list came up with nothing in it, and no theme but the
 * built-in ones was selectable, which made every manual pass on localization or theming
 * impossible to run against a plugin build.
 *
 * Sync rather than Copy so a language file deleted from the repository disappears here too.
 */
val prepareManualQaLanguages by tasks.registering(Sync::class) {
    group = "application"
    description = "Stages the language files for manual QA."
    from(rootProject.layout.projectDirectory.dir("languages"))
    into(manualQaDirectory.map { it.dir("app-data/languages") })
}

val prepareManualQaThemes by tasks.registering(Sync::class) {
    group = "application"
    description = "Stages the bundled themes for manual QA."
    from(rootProject.layout.projectDirectory.dir("themes"))
    into(manualQaDirectory.map { it.dir("app-data/themes") })
}

val prepareManualQaIcons by tasks.registering(Sync::class) {
    group = "application"
    description = "Stages the icon sets for manual QA."
    // Only the sets that are not bundled. Lucide ships inside the module's resources, the way the
    // English strings do, so the application is never iconless however the data directory looks.
    from(rootProject.layout.projectDirectory.dir("icons"))
    into(manualQaDirectory.map { it.dir("app-data/icons") })
}

val prepareManualQaRuntime by tasks.registering(Delete::class) {
    dependsOn(prepareManualQaPlugins, prepareManualQaLanguages, prepareManualQaThemes, prepareManualQaIcons)
    // Always inspect freshly staged JARs while retaining the tester's other settings.
    delete(manualQaDirectory.map { it.file("app-data/datastore/plugin_registry.preferences_pb") })
}

tasks.register<JavaExec>("runWithPlugins") {
    group = "application"
    description = "Launches the full CamWork Translate UI with bundled and external plugins for manual QA."
    dependsOn(prepareManualQaRuntime)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(application.mainClass)
    standardInput = System.`in`
    systemProperty("appData", manualQaDirectory.get().dir("app-data").asFile.absolutePath)
}
