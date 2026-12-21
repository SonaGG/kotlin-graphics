/*
 * Copyright 2026 Sona Interactive, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
plugins {
    kotlin("multiplatform")
}

val generated = layout.buildDirectory.dir("generated/d3d11")
val dumps = listOf("d3d11", "dxgi").map { rootProject.layout.projectDirectory.file("$it/win32-dump/$it.txt") }

val generator by configurations.creating {
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}

dependencies {
    generator(project(":generator"))
}

val generate by tasks.registering(JavaExec::class) {
    description = "Generates the d3d11 bindings from the Windows metadata dump."
    classpath = generator
    mainClass.set("gg.sona.graphics.generator.MainKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    inputs.files(dumps)
    outputs.dir(generated)
    args(listOf("win32", generated.get().asFile.path) + dumps.map { it.asFile.path })
}

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generate.map { generated.get().dir("commonMain/kotlin") })
            dependencies {
                api(project(":dxgi"))
            }
        }
        jvmMain {
            kotlin.srcDir(generate.map { generated.get().dir("jvmMain/kotlin") })
        }
        nativeMain {
            kotlin.srcDir(generate.map { generated.get().dir("nativeMain/kotlin") })
        }
    }
}
