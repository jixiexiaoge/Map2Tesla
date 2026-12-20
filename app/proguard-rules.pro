# ===========================================
# R8 安全瘦身规则（只裁剪无用代码，不混淆改名）
# ===========================================
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*

# 特权守护进程与无线 ADB（由外部 app_process 通过类名反射启动，必须完整保留）
-keep class com.navipilot.amap2tesla.privileged.** { *; }
-keep interface com.navipilot.amap2tesla.privileged.** { *; }

# Preserve generated methods of this unusually large data class to avoid ART VerifyError.
-keep,allowobfuscation class com.jixiexiaoge.drivingassist.CarrotManFields {
    *;
}

# CarPlay 协议/JNI/反射回调
-keep class com.shilapi.xcertplay.** { *; }
-keep interface com.shilapi.xcertplay.** { *; }

# 运行时隐藏 API 绕过与 Dexmaker 动态代理
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class com.android.dx.** { *; }
-keep class com.linkedin.dexmaker.** { *; }

# 本地 Web / WebSocket 服务器
-keep class fi.iki.elonen.** { *; }

# BouncyCastle（通过 JCA Provider 反射查找算法实现）
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.ec.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.edec.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.x509.** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.ChaCha** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.Poly1305** { *; }
-keep class org.bouncycastle.crypto.** { *; }

# Native 方法保留
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# 抑制三方库非关键缺失引用警告
-dontwarn org.bouncycastle.**
-dontwarn com.android.dx.**
-dontwarn com.linkedin.dexmaker.**
-dontwarn fi.iki.elonen.**
-dontwarn java.lang.invoke.**
-dontwarn javax.naming.**
-dontwarn org.codehaus.**
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn sun.misc.**
-dontwarn dalvik.system.**
