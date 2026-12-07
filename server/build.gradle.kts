plugins {
    kotlin("jvm") version "2.4.0"
    id("application")
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.asyncapi.lsp"
version = "1.0.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    // JSON / YAML
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.1")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.18.1")
    implementation("org.snakeyaml:snakeyaml-engine:2.9")

    // JSON Schema validation
    implementation("com.networknt:json-schema-validator:1.5.9")

    // Logging (to stderr - stdout is the LSP channel)
    implementation("org.apache.logging.log4j:log4j-api:2.23.1")
    implementation("org.apache.logging.log4j:log4j-core:2.23.1")
    implementation("org.apache.logging.log4j:log4j-slf4j2-impl:2.23.1")

    testImplementation(platform("org.junit:junit-bom:5.10.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.junit.jupiter:junit-jupiter-params")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine")
    testImplementation("org.assertj:assertj-core:3.27.3")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = providers.systemProperty("debug.file").isPresent }
    listOf("debug.file", "asyncapi.tck", "asyncapi.spec").forEach { key -> providers.systemProperty(key).orNull?.let { systemProperty(key, it) } }
}

application {
    applicationName = "asyncapi-lsp-server"
    mainClass = "com.asyncapi.lsp.MainKt"
}

tasks.shadowJar {
    archiveBaseName.set("asyncapi-lsp-server")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}

/**
 * Copies JSON Schemas from a local checkout of asyncapi/spec-json-schemas into resources.
 *
 * ./gradlew syncSchemas -PspecJsonSchemas=/path/to/spec-json-schemas
 */
tasks.register("syncSchemas") {
    group = "asyncapi"
    description = "Copies draft-07 schemas from a spec-json-schemas checkout into src/main/resources/schemas"
    doLast {
        val repo = file(
            providers.gradleProperty("specJsonSchemas").orNull
                ?: "../../spec-json-schemas"
        )
        val source = repo.resolve("draft-07")
        require(source.isDirectory) { "No draft-07 directory in $repo" }
        val target = file("src/main/resources/schemas/draft-07")
        delete(target)
        copy {
            from(source)
            into(target)
            include("**/*.json")
            exclude("**/*-bundled*.json", "**/examples/**")
        }
        val commit = providers.exec {
            commandLine("git", "-C", repo.absolutePath, "rev-parse", "HEAD")
        }.standardOutput.asText.get().trim()
        file("src/main/resources/schemas/SOURCE").writeText(
            "asyncapi/spec-json-schemas@$commit (draft-07)\n"
        )
    }
}
