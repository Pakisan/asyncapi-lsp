import org.jreleaser.model.Active
import org.jreleaser.model.Signing

plugins {
    kotlin("jvm") version "2.4.0"
    id("application")
    id("com.gradleup.shadow") version "9.6.1"
    id("org.jreleaser") version "1.27.0"
}

group = "com.asyncapi.lsp"
// The version being built and released. -Pasyncapi.lsp.version=<version> builds another one.
version = providers.gradleProperty("asyncapi.lsp.version").getOrElse("1.0.0-rc.1")

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    // JSON / YAML
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.12")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.18.1")
    implementation("org.snakeyaml:snakeyaml-engine:2.9")

    // JSON Schema validation
    implementation("com.networknt:json-schema-validator:1.5.9")

    // Logging (to stderr - stdout is the LSP channel)
    implementation("org.apache.logging.log4j:log4j-api:2.25.5")
    implementation("org.apache.logging.log4j:log4j-core:2.25.5")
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
    // Read back by `--version`.
    manifest { attributes("Implementation-Title" to "asyncapi-lsp-server", "Implementation-Version" to project.version) }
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

// ---- the release: JReleaser publishes the server jar and the VS Code extension to GitHub releases ----
//
// The same configuration runs from a developer's machine and from .github/workflows/release.yml; see docs/releasing.md.
// Nothing secret lives here: the GitHub token and the PGP key come from the environment (JRELEASER_GITHUB_TOKEN,
// JRELEASER_GPG_PUBLIC_KEY, JRELEASER_GPG_SECRET_KEY, JRELEASER_GPG_PASSPHRASE) or from ~/.jreleaser/config.toml.

/** The VS Code extension, when `vsce package` has been run in ../vscode-extension: named after its package.json version. */
val vsix = providers.fileContents(rootProject.layout.projectDirectory.file("../vscode-extension/package.json")).asText.map { json ->
    val extensionVersion = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: "unknown"
    file("../vscode-extension/asyncapi-lsp-$extensionVersion.vsix")
}

/** What a release uploads, under the names it is published with: asyncapi-lsp-server-<version>.jar and the VSIX, if built. */
val releaseArtifacts by tasks.registering(Sync::class) {
    group = "release"
    description = "Collects the versioned server jar and the VS Code extension into build/release for JReleaser."
    val version = project.version.toString()
    inputs.property("version", version)
    from(tasks.shadowJar) { rename { "asyncapi-lsp-server-$version.jar" } }
    from(vsix.map { if (it.isFile) listOf(it) else emptyList() })
    into(layout.buildDirectory.dir("release"))
}

jreleaser {
    gitRootSearch.set(true)
    // -Pasyncapi.lsp.dryrun=true: every step runs, nothing is created, uploaded or pushed.
    dryrun.set(providers.gradleProperty("asyncapi.lsp.dryrun").map { it.toBoolean() }.orElse(false))

    project {
        name.set("asyncapi-lsp")
        description.set("AsyncAPI 2.x/3.x language server")
        longDescription.set("A language server for AsyncAPI documents and component files in JSON and YAML: validation, completion, \$ref navigation, refactorings.")
        authors.set(listOf("Pavel Bodiachevskii"))
        license.set("Apache-2.0")
        inceptionYear.set("2025")
        links {
            homepage.set("https://github.com/Pakisan/asyncapi-lsp")
            bugTracker.set("https://github.com/Pakisan/asyncapi-lsp/issues")
        }
    }

    // A platform-neutral jar that runs on the user's Java 21, and the VSIX: uploaded as they are, no archive or runtime image.
    files {
        glob {
            pattern.set(layout.buildDirectory.dir("release").get().asFile.absolutePath + "/*.{jar,vsix}")
        }
    }

    // One checksums_sha256.txt for everything uploaded.
    checksum {
        name.set("checksums.txt") // written as checksums_sha256.txt
        individual.set(false)
        files.set(true)
        algorithm("SHA-256")
    }

    // Armored PGP signatures (.asc) for every file and the checksums, only when a passphrase is in the environment.
    // CI hands the key over in memory; on a developer's machine the local gpg (and its agent) signs.
    signing {
        active.set(if (providers.environmentVariable("JRELEASER_GPG_PASSPHRASE").isPresent) Active.ALWAYS else Active.NEVER)
        armored.set(true)
        mode.set(if (providers.environmentVariable("JRELEASER_GPG_SECRET_KEY").isPresent) Signing.Mode.MEMORY else Signing.Mode.COMMAND)
    }

    release {
        github {
            repoOwner.set("Pakisan")
            name.set("asyncapi-lsp")
            tagName.set("v{{projectVersion}}")
            releaseName.set("{{projectVersion}}")
            // 1.2.3-rc.1, 1.2.3-eap.1, 1.2.3-beta.1 ... are published as pre-releases.
            prerelease { pattern.set(".*-(alpha|beta|eap|rc)\\.\\d+") }
            // The release text is written by hand on GitHub (draft: docs/release-notes/), not generated from commits.
            changelog {
                enabled.set(false)
            }
        }
    }
}

tasks.matching { it.name.startsWith("jreleaser") && it.name != "jreleaserInit" }.configureEach {
    dependsOn(releaseArtifacts)
    // A release talks to GitHub: it is never up to date, whatever the files on disk say.
    outputs.upToDateWhen { false }
}
