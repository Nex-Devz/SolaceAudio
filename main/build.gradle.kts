plugins {
    java
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

repositories {
    mavenCentral()
    maven("https://maven.lavalink.dev/releases")
    maven("https://maven.lavalink.dev/snapshots")
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("org.jsoup:jsoup:1.16.1")
    testImplementation("org.jsoup:jsoup:1.16.1")
    compileOnly("dev.arbjerg:lavaplayer:2.2.7")
    compileOnly("dev.arbjerg.lavalink:plugin-api:4.3.0")
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.17.0")
    compileOnly("org.jetbrains:annotations:24.0.1")
    compileOnly("org.slf4j:slf4j-api:2.0.20")
    implementation("com.github.topi314.lavalyrics:lavalyrics:1.0.0")

    testImplementation("dev.arbjerg:lavaplayer:2.2.7")
    testImplementation("dev.arbjerg.lavalink:plugin-api:4.3.0")
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.17.0")
    testImplementation("com.github.topi314.lavalyrics:lavalyrics:1.0.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("file.encoding", "UTF-8")
    // Allow opt-in network diagnostics to be triggered with -Dsolace.yt.probe=true
    listOf("solace.yt.probe", "solaceaudio.liveTests").forEach { key ->
        (System.getProperty(key))?.let { systemProperty(key, it) }
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "solaceaudio-main"
        }
    }
}

