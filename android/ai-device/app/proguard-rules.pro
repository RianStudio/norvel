# JNI & native bindings
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class net.zetetic.database.** { *; }

# Gson reflection-serialized models
-keep class app.rianstudio.norvel.core.account.StoredRetainedLogin { *; }
-keep class app.rianstudio.norvel.core.account.StoredCookie { *; }
-keep class app.rianstudio.norvel.chat.StoredCloudConfig { *; }
