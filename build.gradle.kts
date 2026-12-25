plugins {
    id("java")
    id("application")
}

group = "kr.kro.backas"
version = "3.3.3-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://jitpack.io")
    maven("https://m2.dv8tion.net/releases")
    maven("https://maven.lavalink.dev/releases")
    maven("https://maven.lavalink.dev/snapshots")
    maven("https://maven.topi.wtf/releases")
}

dependencies {
    implementation("commons-configuration:commons-configuration:1.10")
    testImplementation(platform("org.junit:junit-bom:5.9.2"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.9.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    implementation("net.dv8tion:JDA:6.6.0")
    implementation("club.minnced:jdave-api:0.1.8")
    compileOnly("net.java.dev.jna:jna:4.4.0")
    runtimeOnly("club.minnced:jdave-native-win-x86-64:0.1.8")
    runtimeOnly("club.minnced:jdave-native-linux-x86-64:0.1.8")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.15.2")
    implementation("org.slf4j:slf4j-api:2.0.5")
    implementation("com.github.JustRed23:lavadsp:0.7.7-1")
    implementation("ch.qos.logback:logback-classic:1.4.12")

    implementation("dev.arbjerg:lavaplayer:2.2.7")
    implementation("com.github.ashton045.youtube-source:v2:1ddb648257")
    implementation("com.github.topi314.lavasrc:lavasrc:4.8.3")

    implementation("com.google.api-client:google-api-client:2.2.0")
    implementation("org.jsoup:jsoup:1.15.3")
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
}

application {
    mainClass.set("kr.kro.backas.Main")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Dfile.encoding=UTF-8")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("jdk.httpserver.maxConnections", "64")
}

tasks.processResources {
    val projectVersion = version.toString()
    inputs.property("version", projectVersion)
    filesMatching("version.properties") {
        expand(mapOf("version" to projectVersion))
    }
}

tasks.register<Jar>("fatJar") {
    archiveFileName.set("JDA-Luffia-1.0.0-SNAPSHOT-all.jar")
    group = "build"
    description = "의존성을 모두 포함한 단일 실행 jar (java -jar)"
    archiveClassifier.set("all")
    manifest {
        attributes["Main-Class"] = "kr.kro.backas.Main"
        attributes["Enable-Native-Access"] = "ALL-UNNAMED"
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/*.EC", "module-info.class")
}

tasks.register<JavaExec>("spotifyLogin") {
    group = "application"
    description = "스포티파이 플레이리스트 읽기용 refresh token 을 발급받습니다"
    mainClass.set("kr.kro.backas.music.source.SpotifyLoginTool")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs = listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}

tasks.register<JavaExec>("llmCompare") {
    group = "application"
    description = "같은 가사와 곡 목록으로 번역 모델 여러 개를 돌려 비교 보고서를 만듭니다"
    mainClass.set("kr.kro.backas.music.lyrics.LlmCompareTool")
    classpath = sourceSets["main"].runtimeClasspath
    workingDir = projectDir
    jvmArgs = listOf("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
        "-Dluffia.cache.dir=build/llm-compare/cache")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

tasks.withType<JavaCompile> {
    options.encoding = Charsets.UTF_8.name()
}
