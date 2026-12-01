import groovy.json.JsonSlurper
import java.net.URL
import java.net.URLEncoder
import kotlin.collections.flatMap

plugins {
    id("net.fabricmc.fabric-loom-remap")
}

enum class Props(val key: String) {
    MinecraftVersion("minecraft_version"),
    MinecraftPackFormat("minecraft_pack_format"),
    AddonDisplayName("addon_display_name"),
    AddonDescription("addon_description"),
    AddonNamespace("addon_namespace"),
    AddonVersion("addon_version"),
    AddonAuthors("addon_authors"),
    ShowbizVersion("showbiz_version"),
    LoaderVersion("loader_version");

    lateinit var value: String

    companion object {
        fun init(project: Project) {
            entries.forEach { prop ->
                val found = project.findProperty(prop.key)?.toString()
                prop.value = found ?: error("Failed to find prop '${prop.key}'!")
            }
        }
    }
}
Props.init(project)

group = Props.AddonNamespace.value
version = Props.AddonVersion.value

repositories {
    mavenCentral()

    maven("https://maven.terraformersmc.com/releases/")
    maven("https://maven.geckolib.com/")
    maven("https://maven.ryanliptak.com/")

    // For Showbiz modrinth builds
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth" } }
        filter { includeGroup("maven.modrinth") }
    }

    // For Showbiz nightly builds
    exclusiveContent {
        forRepository {
            ivy {
                url = uri("https://github.com/FlooferLand/showbiz/releases/download")
                patternLayout { artifact("nightly/[module]-[revision].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("flooferland", "showbiz") }
    }
}

tasks.withType<ProcessResources>().configureEach {
    duplicatesStrategy = DuplicatesStrategy.WARN
    exclude("**/*.lnk", "**/*.exe", "**/*.dll", "**/*.so", "**/*.jar")
    exclude("projects")
    exclude(".vscode")

    // Inserting strings into what-not
    val properties = buildMap {
        Props.entries.forEach { put(it.key, it.value) }
    }

    val namespace = Props.AddonNamespace.value
    filesMatching("fabric.mod.json") { expand(properties) }
    filesMatching("pack.mcmeta") { expand(properties) }
    filesMatching("META-INF/neoforge.mods.toml") { expand(properties) }
    filesMatching("data/${namespace}/showbiz.addon.toml") { expand(properties) }
}

dependencies {
    minecraft("com.mojang:minecraft:${Props.MinecraftVersion.value}")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:${Props.LoaderVersion.value}")

    if (Props.ShowbizVersion.value == "*") {
        modRuntimeOnly("flooferland:showbiz:nightly") { isChanging = true }
    } else {
        modRuntimeOnly("maven.modrinth:showbiz:${Props.ShowbizVersion.value}")
    }
}

@Suppress("UNCHECKED_CAST")
val showbizInstall = tasks.register("showbizInstall") {
    description = "Responsible for installing the latest version of the Showbiz mod"
    group = "showbiz"

    var showbizVersion = Props.ShowbizVersion.value
    val modsDir = file("${project.projectDir}/run/mods")
    if (!modsDir.exists()) modsDir.mkdirs()

    doFirst {
        for (file in modsDir.listFiles()!!) {
            runCatching { file.delete() }
        }
    }
    doLast {
        fun downloadVersion(versions: List<Map<*, *>>) {
            val latestValid = versions.firstOrNull { (it["game_versions"] as List<String>).contains(Props.MinecraftVersion.value) }
            if (latestValid != null) {
                val files = latestValid["files"] as List<Map<String, *>>
                val fileData = files.firstOrNull() { it["primary"] == true } ?: files.first()
                val downloadUrl = fileData["url"].toString()
                val filename = fileData["filename"].toString()

                val targetFile = File(modsDir, filename)
                if (!targetFile.exists()) {
                    logger.lifecycle("Downloading mod: $filename")
                    URL(downloadUrl).openStream().use { input ->
                        targetFile.outputStream().use { input.copyTo(it) }
                    }
                } else {
                    logger.lifecycle("Found mod: $filename")
                }
            }
        }

        val projectVersions = JsonSlurper().parseText(URL("https://api.modrinth.com/v2/project/showbiz/version").readText()) as List<Map<*, *>>
        val fabricVersionEntry = projectVersions.find {
            it["version_number"] == showbizVersion && (it["loaders"] as List<*>).contains("fabric")
        } ?: error("Could not find version $showbizVersion for Showbiz")
        showbizVersion = fabricVersionEntry["id"] as String
        downloadVersion(projectVersions)

        val json = JsonSlurper().parseText(URL("https://api.modrinth.com/v2/project/showbiz/version/$showbizVersion").readText()) as Map<*, *>
        val requirements = json["dependencies"] as? List<Map<*, *>> ?: return@doLast
        requirements.forEach { req ->
            val pid = req["project_id"] as String
            val ld = URLEncoder.encode("[\"fabric\"]", "UTF-8")
            val versions = JsonSlurper().parseText(URL("https://api.modrinth.com/v2/project/$pid/version?loaders=$ld").readText()) as List<Map<*, *>>
            downloadVersion(versions)
        }
    }
}
