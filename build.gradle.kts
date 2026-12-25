plugins {
    id("com.android.application") version "9.3.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

tasks.register("verifyArchitecture") {
    group = "verification"
    description = "Checks Xposed metadata and tracked files before publishing source."
    dependsOn(":app:validateModulePropVersion")

    val root = layout.projectDirectory.asFile
    val gitDirectory = root.resolve(".git")
    val trackedFiles = providers.exec {
        workingDir(root)
        commandLine("git", "-c", "safe.directory=${root.invariantSeparatorsPath}", "ls-files", "-z")
    }.standardOutput.asText

    doLast {
        if (!gitDirectory.exists()) return@doLast

        val forbiddenPrefixes = listOf(
            ".claude/",
            ".codex/",
            ".gradle/",
            ".idea/",
            ".kotlin/",
            ".pi/",
            "app/.cxx/",
            "app/release/",
            "build/",
            "io/",
            "key/",
            "local/",
            "local_docs/",
            "log/",
            "output/",
            "target_app/",
            "tmp_jadx_async/",
            "tools/",
        )
        val forbiddenExtensions = setOf(
            "aab",
            "apk",
            "apks",
            "db",
            "dex",
            "har",
            "hprof",
            "jks",
            "key",
            "keystore",
            "log",
            "p12",
            "pcap",
            "pem",
            "pfx",
            "prof",
            "rar",
            "so",
            "sqlite",
            "zip",
            "7z",
        )
        val forbidden = trackedFiles.get()
            .split('\u0000')
            .filter { it.isNotEmpty() }
            .filter { path ->
                val normalized = path.replace('\\', '/').lowercase()
                val fileName = normalized.substringAfterLast('/')
                val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
                normalized == "agents.md" ||
                    normalized == "local.properties" ||
                    normalized == "build.log" ||
                    (fileName.startsWith(".env") && fileName != ".env.example") ||
                    forbiddenPrefixes.any(normalized::startsWith) ||
                    "/build/" in normalized ||
                    extension in forbiddenExtensions
            }

        if (forbidden.isNotEmpty()) {
            throw org.gradle.api.GradleException(
                "Local, generated, reverse-engineering, or sensitive files must never be tracked. " +
                    "Do not bypass .gitignore with git add -f. Remove them from the index with " +
                    "git rm --cached while keeping the local files:" +
                    System.lineSeparator() +
                    forbidden.joinToString(System.lineSeparator()),
            )
        }
    }
}
