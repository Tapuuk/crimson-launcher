plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.jar {
    archiveFileName.set("stats-agent.jar")
    manifest {
        attributes(
            "Premain-Class" to "com.phonelauncher.agent.StatsAgent",
            "Agent-Class" to "com.phonelauncher.agent.StatsAgent",
        )
    }
}
