plugins {
	id("com.android.application")
}

android {
	namespace = "io.github.ulysseszh.pwainstaller"
	compileSdk = 37
	buildToolsVersion = "37.0.0"
	defaultConfig {
		applicationId = "io.github.ulysseszh.pwainstaller"
		minSdk = 24
		targetSdk = 37
		versionCode = 1
		versionName = "1.0.0"
		testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
	}
	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_11
		targetCompatibility = JavaVersion.VERSION_11
		isCoreLibraryDesugaringEnabled = true
	}
	buildTypes { release { isMinifyEnabled = false } }
	packaging { resources.excludes += listOf("META-INF/versions/**", "META-INF/*.kotlin_module", "META-INF/DEPENDENCIES") }
	lint { disable += "QueryAllPackagesPermission" }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) } }

/** Share only the fallback PNG with the installer and JVM metadata tests. */
abstract class StageFallbackIcon : DefaultTask() {
	@get:InputFile abstract val sourceIcon: RegularFileProperty

	@get:OutputDirectory abstract val outputDirectory: DirectoryProperty

	@TaskAction fun stage() {
		val destination = outputDirectory.file("web_icon.png").get().asFile
		destination.parentFile.mkdirs()
		sourceIcon.get().asFile.copyTo(destination, overwrite = true)
	}
}
val fallbackIcon =
	tasks.register<StageFallbackIcon>("stageFallbackIcon") {
		sourceIcon.set(layout.projectDirectory.file("../runtime/src/main/res/drawable/web_icon.png"))
		outputDirectory.set(layout.buildDirectory.dir("generated/fallbackIcon"))
	}

evaluationDependsOn(":runtime")
evaluationDependsOn(":runtime-ui")

abstract class StageRuntimeTemplate : DefaultTask() {
	@get:InputFile abstract val templateApk: RegularFileProperty

	@get:InputFile abstract val browserTemplateApk: RegularFileProperty

	@get:OutputDirectory abstract val outputDirectory: DirectoryProperty

	@TaskAction fun stage() {
		val destination = outputDirectory.file("runtime.apk").get().asFile
		destination.parentFile.mkdirs()
		templateApk.get().asFile.copyTo(destination, overwrite = true)
		browserTemplateApk.get().asFile.copyTo(outputDirectory.file("runtime-ui.apk").get().asFile, overwrite = true)
	}
}
val template =
	tasks.register<StageRuntimeTemplate>("copyRuntimeTemplate") {
		dependsOn(":runtime:assembleRelease", ":runtime-ui:assembleRelease")
		templateApk.set(
			project(":runtime").tasks.named("packageRelease").flatMap {
				project(":runtime").layout.buildDirectory.file("outputs/apk/release/runtime-release-unsigned.apk")
			}
		)
		browserTemplateApk.set(
			project(":runtime-ui").tasks.named("packageRelease").flatMap {
				project(":runtime-ui").layout.buildDirectory.file("outputs/apk/release/runtime-ui-release-unsigned.apk")
			}
		)
		outputDirectory.set(layout.buildDirectory.dir("generated/templateAssets"))
	}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
	variant.sources.assets?.addGeneratedSourceDirectory(template, StageRuntimeTemplate::outputDirectory)
	variant.sources.resources?.addGeneratedSourceDirectory(fallbackIcon, StageFallbackIcon::outputDirectory)
}

dependencies {
	implementation(project(":core"))
	implementation(project(":browser"))
	implementation(libs.work.runtime)
	implementation(libs.api)
	implementation(libs.provider)
	implementation(libs.appcompat)
	implementation(libs.core)
	implementation(libs.webkit)
	implementation(libs.recyclerview)
	implementation(libs.material)
	implementation(libs.apksig)
	implementation(libs.jsoup)
	implementation(libs.androidsvg.aar)
	implementation(libs.bcprov.jdk15to18)
	implementation(libs.bcpkix.jdk15to18)
	coreLibraryDesugaring(libs.desugar.jdk.libs)
	testImplementation(libs.junit)
	testImplementation(libs.json)
	androidTestImplementation(libs.runner)
	androidTestImplementation(libs.ext.junit)
}
tasks.withType<Test>().configureEach { dependsOn(template) }
