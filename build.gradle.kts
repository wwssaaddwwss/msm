plugins {
    java
    application
    // GraalVM native-image support. Only the nativeCompile task needs a
    // GraalVM installation; regular build/test run on any JDK 21.
    id("org.graalvm.buildtools.native") version "1.1.21"
}

group = "org.wwss"
version = "1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation(platform("org.junit:junit-bom:5.10.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    // No toolchain block: compile with the JDK running Gradle (21+).
    // This also keeps nativeCompile on the GraalVM JDK the user points
    // JAVA_HOME at, instead of a separately provisioned toolchain.
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

application {
    mainClass.set("org.wwss.msm.Main")
}

graalvmNative {
    binaries {
        named("main") {
            imageName.set("msm")
            mainClass.set("org.wwss.msm.Main")
            buildArgs.add("--no-fallback")
        }
    }
}

tasks.compileJava {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    // Shim tests connect to a 127.0.0.1 daemon; preferring IPv4 avoids
    // dual-stack loopback quirks on some systems.
    jvmArgs("-Djava.net.preferIPv4Stack=true")
}

// Fat jar: `java -jar build/libs/msm-1.0.jar` works without extra setup.
tasks.jar {
    manifest {
        attributes["Main-Class"] = "org.wwss.msm.Main"
        attributes["Implementation-Title"] = "MSM"
        attributes["Implementation-Version"] = version
    }
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

// Dev run directory, like Minecraft mod development: `./gradlew run`
// starts msm with run/ as its home (msm.json, Servers/, logs live there).
// run/ is gitignored, so manual test data never gets committed.
tasks.named<JavaExec>("run") {
    val runDir = layout.projectDirectory.dir("run").asFile
    workingDir = runDir
    environment("MSM_HOME", runDir.absolutePath)
    doFirst { runDir.mkdirs() }
}
