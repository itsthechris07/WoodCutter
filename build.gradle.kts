plugins {
    java
    alias(libs.plugins.shadow)
}

group = "com.christian34.woodcutter"
version = "3.4.1"

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://hub.spigotmc.org/nexus/content/repositories/snapshots/")
    // WorldGuard
    maven("https://maven.enginehub.org/repo/")
    // PlaceholderAPI
    maven("https://repo.extendedclip.com/releases/")
}

// what only Paper and Folia have (components, region schedulers), compiled against their api and loaded only there
val paper: SourceSet = sourceSets.create("paper") {
    compileClasspath += sourceSets.main.get().output
}

// Adventure for the texts: Spigot has none, so it is put into the jar as it is (not relocated) - Paper loads its own
// classes first, so the plugin and the server share them there
val adventure: Configuration = configurations.create("adventure")
configurations.compileOnly { extendsFrom(adventure) }

// the versions are in gradle/libs.versions.toml
dependencies {
    // the plugin only uses the api of Spigot, compiled against the oldest supported version (1.21), so neither newer
    // api nor the one of Paper can slip in - the tests run on Paper (testImplementation below)
    compileOnly(libs.spigot.api)
    // the version of Paper 1.21
    adventure(libs.adventure.minimessage)
    adventure(libs.adventure.legacy)
    adventure(libs.adventure.plain)
    "paperCompileOnly"(libs.paper.api)
    "paperCompileOnly"(libs.annotations)
    compileOnly(libs.annotations)

    // optional plugins (softdepend), their classes are only used if they are installed
    compileOnly(libs.worldguard)
    compileOnly(libs.placeholderapi)

    implementation(libs.bstats)

    // tests run the plugin against a mocked Paper server
    testImplementation(libs.paper.test)
    testImplementation(libs.mockbukkit)
    testImplementation(libs.placeholderapi)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.annotations)
    testRuntimeOnly(libs.junit.launcher)
}

sourceSets.test {
    compileClasspath += paper.output
    runtimeClasspath += paper.output
}

// the same tests once more on other Minecraft versions (Paper api and MockBukkit of that version):
// the oldest supported one (1.21.x) and the newest one, so the plugin keeps working on all of them
val versionTests = mapOf(
    "test121" to listOf(libs.paper.test121, libs.mockbukkit121),
    "test263" to listOf(libs.paper.test263, libs.mockbukkit263),
)
versionTests.forEach { (name, libraries) ->
    sourceSets.create(name) {
        java.setSrcDirs(sourceSets.test.get().java.srcDirs)
        resources.setSrcDirs(sourceSets.test.get().resources.srcDirs)
        // the plugin first, else the config.yml of PlaceholderAPI would be found as its resource
        compileClasspath = sourceSets.main.get().output + paper.output + compileClasspath
        runtimeClasspath = sourceSets.main.get().output + paper.output + runtimeClasspath
    }
    dependencies {
        libraries.forEach { "${name}Implementation"(it) }
        "${name}Implementation"(libs.placeholderapi)
        "${name}Implementation"(platform(libs.junit.bom))
        "${name}Implementation"(libs.junit.jupiter)
        "${name}Implementation"(libs.annotations)
        "${name}RuntimeOnly"(libs.junit.launcher)
        "${name}RuntimeOnly"(libs.bstats)
    }
}

tasks {
    withType<JavaCompile>().configureEach {
        options.encoding = Charsets.UTF_8.name()
    }
    // all test tasks: no bStats or update check from tests
    withType<Test>().configureEach {
        useJUnitPlatform()
        systemProperty("woodcutter.offline", "true")
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    processResources {
        // read at configuration time, Task.project is not allowed while the task runs (Gradle 10)
        val pluginVersion = project.version.toString()
        inputs.property("version", pluginVersion)
        filesMatching("plugin.yml") {
            expand("version" to pluginVersion)
        }
    }
    // the code of the plugin: 1.21.x servers run on Java 21
    listOf(compileJava, named<JavaCompile>("compilePaperJava")).forEach { compile ->
        compile {
            options.release = 21
            options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:removal"))
        }
    }

    build {
        dependsOn(shadowJar)
    }
    // the plugin is only usable with its libraries, the plain jar would just be mistaken for it
    jar {
        enabled = false
    }

    // the same tests with the platform of Spigot (legacy texts, BukkitScheduler) on the mocked Paper server
    val testSpigot = register<Test>("testSpigot") {
        description = "Runs the tests with the platform of Spigot."
        group = "verification"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        systemProperty("woodcutter.platform", "spigot")
    }
    check {
        dependsOn(testSpigot)
    }
    versionTests.forEach { (name, libraries) ->
        val versionTest = register<Test>(name) {
            description = "Runs the tests with Paper ${libraries.first().get().version}."
            group = "verification"
            testClassesDirs = sourceSets[name].output.classesDirs
            classpath = sourceSets[name].runtimeClasspath
        }
        check {
            dependsOn(versionTest)
        }
    }

    // copies the plugin into the update folder of a local test server (swapped in on its next start);
    // set serverPluginsDir in the (git-ignored) gradle.properties to enable
    providers.gradleProperty("serverPluginsDir").orNull?.takeIf { it.isNotBlank() }?.let { pluginsDir ->
        val deployPlugin = register<Copy>("deployPlugin") {
            from(shadowJar)
            into(file(pluginsDir).resolve("update"))
        }
        build {
            finalizedBy(deployPlugin)
        }
    }
    shadowJar {
        archiveClassifier = ""
        exclude("META-INF/maven/**")
        // release jars are kept outside of build/, so a clean does not remove them
        destinationDirectory = layout.projectDirectory.dir("release")
        // bStats refuses to start unless relocated
        relocate("org.bstats", "com.christian34.woodcutter.libs.bstats")
        from(paper.output)
        // set as a whole: add() would drop the default runtimeClasspath (bStats) of the convention
        configurations = listOf(project.configurations.runtimeClasspath.get(), adventure)
        dependencies {
            exclude(dependency("org.jetbrains:annotations:.*"))
        }
    }
}
