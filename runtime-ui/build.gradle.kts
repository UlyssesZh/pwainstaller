plugins {
	id("com.android.application")
}
android {
	namespace = "io.github.ulysseszh.pwainstaller.runtime"
	compileSdk = 37
	buildToolsVersion = "37.0.0"
	defaultConfig {
		applicationId = "io.github.ulysseszh.pwainstaller.template"
		minSdk = 24
		targetSdk = 37
		versionCode = 1
		versionName = "1.0.0"
	}
	compileOptions {
		sourceCompatibility = JavaVersion.VERSION_11
		targetCompatibility = JavaVersion.VERSION_11
	}
	sourceSets.getByName("main").apply {
		kotlin.directories += "../runtime/src/main/java"
		res.directories += "../runtime/src/main/res"
		assets.directories += "../runtime/src/main/assets"
		manifest.srcFile("../runtime/src/main/AndroidManifest.xml")
	}
	buildTypes {
		release {
			isMinifyEnabled = true
			isShrinkResources = true
			proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "../runtime/proguard-rules.pro", "proguard-rules.pro")
		}
	}
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11) } }

evaluationDependsOn(":runtime")

/** Import the runtime's generated icons through the public variant source API. */
abstract class StageRuntimeIcons : DefaultTask() {
	@get:InputDirectory abstract val sourceDirectory: DirectoryProperty

	@get:OutputDirectory abstract val outputDirectory: DirectoryProperty

	@TaskAction fun stage() {
		val destination = outputDirectory.get().asFile
		destination.deleteRecursively()
		check(sourceDirectory.get().asFile.copyRecursively(destination, overwrite = true))
	}
}
val runtimeIcons = tasks.register<StageRuntimeIcons>("stageRuntimeIcons") {
	dependsOn(":runtime:generateIconDensities")
	sourceDirectory.set(project(":runtime").tasks.named("generateIconDensities").flatMap {
		project(":runtime").layout.buildDirectory.dir("generated/iconDensities")
	})
	outputDirectory.set(layout.buildDirectory.dir("generated/runtimeIcons"))
}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
	variant.sources.res?.addGeneratedSourceDirectory(runtimeIcons, StageRuntimeIcons::outputDirectory)
}
dependencies {
	implementation(project(":browser"))
	implementation(project(":core"))
	implementation(libs.material)
}
