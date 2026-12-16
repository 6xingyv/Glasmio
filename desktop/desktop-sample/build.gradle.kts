plugins { application }
dependencies {
    implementation(project(":glasmio-preference"))
    implementation(project(":glasmio-scaffold"))
}
application { mainClass.set("io.github.neoruaa.glasmio.desktop.MainKt") }
