plugins {
    java
}

group = "com.cuffcl"
version = "1.1.0"

val paperApiVersion = "1.21.11-R0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
    maven("https://maven.enginehub.org/repo/")
    maven("https://repo.fancyinnovations.com/releases/")
    maven("https://jitpack.io")
}

// Optional integrations are compile-only: each one lives in its own adapter class that is only
// loaded when the matching plugin is present on the server.
val integrationApis by configurations.creating
configurations.compileOnly { extendsFrom(integrationApis) }
configurations.testImplementation { extendsFrom(integrationApis) }

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    // the connection filter of the hand view (cinematic/PacketHands); Paper 1.21.11 ships netty 4.2.7
    compileOnly("io.netty:netty-transport:4.2.7.Final")

    integrationApis("xyz.jpenilla:squaremap-api:1.3.12") { isTransitive = false }
    integrationApis("me.clip:placeholderapi:2.12.3") { isTransitive = false }
    integrationApis("com.sk89q.worldguard:worldguard-bukkit:7.0.17") { isTransitive = false }
    integrationApis("com.sk89q.worldguard:worldguard-core:7.0.17") { isTransitive = false }
    integrationApis("com.sk89q.worldedit:worldedit-core:7.4.2") { isTransitive = false }
    integrationApis("com.sk89q.worldedit:worldedit-bukkit:7.4.2") { isTransitive = false }
    integrationApis("de.oliver:FancyNpcs:2.9.2") { isTransitive = false }
    integrationApis("de.oliver:FancyHolograms:2.10.0") { isTransitive = false }
    integrationApis("com.github.angeschossen:LandsAPI:7.25.4") { isTransitive = false }
    integrationApis("com.github.MilkBowl:VaultAPI:1.7.1") { isTransitive = false }

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.116.3")
    testImplementation(platform("org.junit:junit-bom:6.0.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.53.4.0")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
}

tasks.processResources {
    val props = mapOf("version" to project.version)
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1536m"
    // several tests count days and weeks in local time
    systemProperty("user.timezone", "Europe/Paris")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.jar {
    archiveFileName = "BlackMarket-${project.version}.jar"
    manifest {
        // Only public APIs are used (no server internals), so Paper can skip remapping on load.
        attributes("paperweight-mappings-namespace" to "mojang")
    }
}

tasks.register("printIntegrationClasspath") {
    doLast { println(integrationApis.files.joinToString("\n")) }
}
