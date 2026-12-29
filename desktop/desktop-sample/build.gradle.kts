plugins { application }
dependencies {
    implementation(project(":glasmio-preference"))
    implementation(project(":glasmio-scaffold"))
    implementation(project(":glasmio-window"))
}
application { mainClass.set("io.github.neoruaa.glasmio.desktop.MainKt") }
