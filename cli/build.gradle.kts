plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    implementation(project(":core"))
    testImplementation(libs.junit)
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("org.sleeptone.cli.MainKt")
}

tasks.withType<JavaExec>().configureEach {
    // 让 CLI 能直接读到仓库根目录下的相对路径
    workingDir = rootDir
}
