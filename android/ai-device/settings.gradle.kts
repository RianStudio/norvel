pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository {
                ivy {
                    name = "SherpaOnnxReleases"
                    url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/")
                    patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.k2fsa.sherpa", "sherpa-onnx-static-link-onnxruntime") }
        }
        exclusiveContent {
            forRepository {
                ivy {
                    name = "SherpaOnnxModels"
                    url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/")
                    patternLayout { artifact("asr-models/[module]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.k2fsa.sherpa.models", "sherpa-onnx-streaming-zipformer-multi-zh-hans-int8") }
        }
    }
}

rootProject.name = "norvel-android"
include(":app")
include(":client", ":rian-theme")
project(":client").projectDir = file("../../clients/android")
project(":rian-theme").projectDir = file("../rian-theme")
