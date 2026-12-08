import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    java
    idea
}

idea {
    module {
        // 运行时目录和 native 二进制（.dll）不需要被 IDE 索引
        excludeDirs.add(file("run"))
        excludeDirs.add(file("vulkan/natives"))
    }
}

group = "com.cheatbreaker"
version = "1.7.10"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
    // 注意：这里刻意不用 options.release。Vulkan 层要用 sun.misc.Unsafe（在 jdk.unsupported 模块里），
    // 而 --release 只看标准 API 签名，看不到它。项目运行时就是 JDK 25（toolchain 与本机一致），
    // 所以用 source/target 兼容级别直接编。1.7.10 的老代码是 Java 8 语法，在 25 下同样编得过。
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

repositories {
    mavenCentral()
}

sourceSets {
    main {
        java {
            // Vulkan 渲染器接入层：GL 模拟（GLCompat）、命令流、JNI 桥、backend 封装
            srcDir("src/vulkan/java")
        }
    }
}

dependencies {
    // 1.7.10 / 1.8.9 两个 checkout 的 libs 长得几乎一样，误拷进来的对家 jar 在这里直接排除：
    // 文件名带对家版本号的整包不参与编译，免得编译期悄悄盯上对家的类、运行时才抛 NoSuchMethodError。
    implementation(fileTree("libs") { include("*.jar"); exclude("*-1.8.9.jar") })

    testImplementation(platform("org.junit:junit-bom:5.12.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    // 刻意不设 options.release：它会覆盖 java{} 里的 source/target 25，
    // 而且 --release 的 API 白名单里没有 sun.misc.Unsafe（jdk.unsupported）。
    // -Xlint:-classfile：第三方 jar 里引用了不在 classpath 上的 J2ObjC 注解（Level.FULL），纯噪音。
    // -Xlint:-removal：astatine 的 Memory/GLCapabilities 必须用 sun.misc.Unsafe 读写 native 内存，
    //   这批方法在 JDK 23+ 被标 forRemoval —— 等真要迁 java.lang.foreign 时再谈，现在压掉警告。
    options.compilerArgs.addAll(listOf("-proc:none", "-Xlint:-options", "-Xlint:-classfile", "-Xlint:-removal", "-Xmaxerrs", "1000"))
}

tasks.processResources {
    // native 渲染器打进 jar 的 /natives/<os>-<arch>/（NativeLoader 按这个路径找）
    from("vulkan/natives") {
        into("natives")
    }
}

tasks.jar {
    manifest {
        attributes("Main-Class" to "Start")
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
}

val launcherDir = providers.gradleProperty("cb.launcherDir")
    .orElse(providers.environmentVariable("APPDATA").map { "$it/CheatBreaker" })
val gameRunDir = layout.projectDirectory.dir("run")

// Fixed heap: the 1.7.10 client allocates thousands of short-lived objects per frame
// (Vec3/AxisAlignedBB/String/IPosition), so a growing heap means more young-GC cycles
// during play; Xms == Xmx keeps G1 in steady state. Override with -Pcb.heap=6G.
val clientHeap = providers.gradleProperty("cb.heap").orElse("4G")

/**
 * JVM flags shared by [runGame] and the released runtime/java.args.
 * Tuned for the G1 collector that is the default since JDK 9 (toolchain here is JDK 25):
 * a low pause target turns GC work into sub-frame hiccups instead of 100 ms hitches.
 * Keep this list free of flags newer than JDK 17 — the release package runs on whatever
 * java.exe the user's machine has.
 */
fun clientJvmArgs(heap: String): List<String> = listOf(
    "-Xms$heap",
    "-Xmx$heap",
    "-XX:+UseG1GC",
    // G1NewSizePercent/G1MaxNewSizePercent are still experimental flags (JDK 17..25), so the
    // unlock has to come first.
    "-XX:+UnlockExperimentalVMOptions",
    "-XX:MaxGCPauseMillis=20",
    "-XX:G1NewSizePercent=25",
    "-XX:G1MaxNewSizePercent=50",
    "-XX:G1ReservePercent=15",
    "-XX:InitiatingHeapOccupancyPercent=30",
    "-XX:+ParallelRefProcEnabled",
    "-XX:+DisableExplicitGC",
    "-XX:+PerfDisableSharedMem",
    "-XX:+AlwaysPreTouch",
    "-XX:AutoBoxCacheMax=20000",
    // 1.7.10 throws NPE/array-index exceptions in hot render/update paths on a bad tick;
    // with fast-throw disabled every repeat builds a full stack trace (~ms each) and the
    // frame time explodes. Flip back to -OmitStackTraceInFastThrow only while debugging.
    "-XX:+OmitStackTraceInFastThrow",
    "-Djava.locale.providers=JRE",
    "--enable-native-access=ALL-UNNAMED",
    // yt.ren.astatine.memory.Memory 用 Unsafe 读 java.nio.Buffer.address（替代 LWJGL3 的 MemoryUtil）
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
)

val prepareGameRun = tasks.register("prepareGameRun") {
    group = "application"
    description = "Creates run/mc and copies the CheatBreaker launcher's natives (without the OpenAL libraries, sound uses the Java Sound backend) and assets into run/ (only files that are missing or changed)"
    val launcher = launcherDir
    val run = gameRunDir
    doLast {
        val downloads = file(launcher.getOrElse("")).resolve("downloads")
        require(downloads.resolve("natives").isDirectory && downloads.resolve("assets/indexes/1.7.10.json").isFile) {
            "CheatBreaker launcher data not found under $downloads. Run the CheatBreaker launcher once (it downloads 1.7.10), or pass -Pcb.launcherDir=<launcher data dir>"
        }
        run.asFile.resolve("mc").mkdirs()
        for (name in listOf("natives", "assets")) {
            val source = downloads.resolve(name)
            val target = run.asFile.resolve(name)
            source.walkTopDown().filter { it.isFile && !it.name.contains("openal", ignoreCase = true) }.forEach { file ->
                val copy = target.resolve(file.relativeTo(source).path)
                if (!copy.isFile || copy.length() != file.length()) {
                    copy.parentFile.mkdirs()
                    file.copyTo(copy, overwrite = true)
                }
            }
        }
    }
}

tasks.register<JavaExec>("runGame") {
    group = "application"
    description = "Starts OpenCheatBreaker with an offline test account (game dir: run/mc)"
    dependsOn(prepareGameRun)
    mainClass = "Start"
    classpath = sourceSets.main.get().runtimeClasspath
    workingDir = gameRunDir.asFile
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    val run = gameRunDir
    val username = providers.gradleProperty("cb.username").orElse("Developer")
    val width = providers.gradleProperty("cb.width").orElse("854")
    val height = providers.gradleProperty("cb.height").orElse("480")
    val extraJvm = providers.gradleProperty("cb.extraJvmArgs").orElse("")
    jvmArgs(clientJvmArgs(clientHeap.get()))
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        val natives = run.asFile.resolve("natives").absolutePath
        listOf("-Djava.library.path=$natives", "-Dorg.lwjgl.librarypath=$natives", "-Dnet.java.games.input.librarypath=$natives") +
            extraJvm.get().split(" ").filter { it.isNotBlank() }
    })
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "--username", username.get(),
            "--gameDir", run.asFile.resolve("mc").absolutePath,
            "--assetsDir", run.asFile.resolve("assets").absolutePath,
            "--uuid", "00000000000000000000000000000001",
            "--accessToken", "0",
            "--userType", "legacy",
            "--width", width.get(),
            "--height", height.get(),
            "--installationID", "00000000-0000-0000-0000-000000000000",
            "--websocketToken", "0",
            "--launcherVersion", "2026.10.0"
        )
    })
}

val releaseId = "OpenCheatBreaker-${project.version}"
val releaseRoot = layout.buildDirectory.dir("release/$releaseId")

val releasePackage = tasks.register("releasePackage") {
    group = "distribution"
    description = "Builds a launcher-style version folder (versions/, libraries/, natives/, start.bat) in build/release"
    dependsOn(tasks.jar)
    val jarFile = tasks.jar.flatMap { it.archiveFile }
    val libsDir = layout.projectDirectory.dir("libs")
    val releaseSource = layout.projectDirectory.dir("release")
    val outputRoot = releaseRoot
    inputs.file(jarFile)
    inputs.dir(libsDir)
    inputs.dir(releaseSource)
    outputs.dir(outputRoot)
    doLast {
        val root = outputRoot.get().asFile
        root.deleteRecursively()

        fun sha1(file: File): String =
            MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

        fun place(artifact: Map<*, *>): File {
            val path = artifact["path"] as String
            val name = path.substringAfterLast('/')
            val source = libsDir.file(name).asFile.takeIf { it.isFile } ?: releaseSource.file("libraries/$path").asFile
            if (!source.isFile) {
                throw GradleException("Library $path is not in libs/ or release/libraries/")
            }
            if (sha1(source) != artifact["sha1"]) {
                throw GradleException("Checksum of $path does not match release/version-template.json")
            }
            val target = File(root, "libraries/$path")
            target.parentFile.mkdirs()
            source.copyTo(target, overwrite = true)
            return target
        }

        val template = LinkedHashMap((JsonSlurper().parse(releaseSource.file("version-template.json").asFile, "UTF-8") as Map<*, *>).entries.associate { it.key as String to it.value })
        template["id"] = releaseId

        val classpath = mutableListOf<String>()
        val nativeJars = mutableListOf<File>()
        for (library in template["libraries"] as List<*>) {
            val downloads = (library as Map<*, *>)["downloads"] as Map<*, *>
            (downloads["artifact"] as Map<*, *>?)?.let {
                place(it)
                classpath += "libraries/" + it["path"]
            }
            ((downloads["classifiers"] as Map<*, *>?)?.get("natives-windows") as Map<*, *>?)?.let { nativeJars += place(it) }
        }

        val versionDir = File(root, "versions/$releaseId")
        versionDir.mkdirs()
        jarFile.get().asFile.copyTo(File(versionDir, "$releaseId.jar"), overwrite = true)
        classpath += "versions/$releaseId/$releaseId.jar"
        File(versionDir, "$releaseId.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(template)) + "\n")

        val nativesDir = File(root, "natives")
        nativesDir.mkdirs()
        for (nativeJar in nativeJars) {
            ZipFile(nativeJar).use { zip ->
                for (entry in zip.entries().asSequence()) {
                    val name = entry.name
                    if (entry.isDirectory || name.startsWith("META-INF/") || name.contains("openal", ignoreCase = true)) {
                        continue
                    }
                    File(nativesDir, name).outputStream().use { out -> zip.getInputStream(entry).use { it.copyTo(out) } }
                }
            }
        }

        val runtimeDir = File(root, "runtime")
        runtimeDir.mkdirs()
        File(runtimeDir, "java.args").writeText(
            (
                listOf("-Djava.library.path=natives") +
                    clientJvmArgs(clientHeap.get()) +
                    listOf("-cp", classpath.joinToString(";"))
                ).joinToString("\n") + "\n"
        )

        File(root, "start.bat").writeText(releaseSource.file("start.bat").asFile.readText().replace("\r\n", "\n").replace("\n", "\r\n"))
        // Same launch, but everything the game prints is teed into log.txt: the [astatine] / [swapchain] / [input] /
        // [viewport] lines are what a remote rendering report needs, and the plain console window is lost on close.
        File(root, "start-log.bat").writeText(releaseSource.file("start-log.bat").asFile.readText().replace("\r\n", "\n").replace("\n", "\r\n"))
        releaseSource.file("README.txt").asFile.copyTo(File(root, "README.txt"), overwrite = true)
        File(root, "tools").mkdirs()
        releaseSource.file("tools/download-assets.ps1").asFile.copyTo(File(root, "tools/download-assets.ps1"), overwrite = true)
    }
}

tasks.register<Zip>("releaseZip") {
    group = "distribution"
    description = "Packs the version folder into build/distributions/$releaseId.zip"
    dependsOn(releasePackage)
    from(layout.buildDirectory.dir("release")) {
        include("$releaseId/**")
    }
    archiveFileName = "$releaseId.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
