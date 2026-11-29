plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.paparazzi)
}

// O plugin do Google so entra se o google-services.json existir. Assim quem
// clona o projeto consegue compilar antes de ter o Firebase configurado,
// e o push simplesmente fica desligado nessa build.
val hasFirebaseConfig = file("google-services.json").exists()
if (hasFirebaseConfig) {
    // O classpath vem do buildscript da raiz, que so carrega o plugin
    // quando este mesmo arquivo existe.
    apply(plugin = "com.google.gms.google-services")
} else {
    logger.warn("google-services.json ausente: build sem push. A chamada so chega com o app vivo.")
}

android {
    namespace = "br.com.voz"
    compileSdk = 35

    defaultConfig {
        applicationId = "br.com.voz"
        minSdk = 26
        targetSdk = 35
        // Versao fica em gradle.properties. Suba voz.versionCode antes de gerar o
        // APK que vai no link: sem isso o Android nao trata como atualizacao.
        versionCode = providers.gradleProperty("voz.versionCode").getOrElse("1").toInt()
        versionName = providers.gradleProperty("voz.versionName").getOrElse("0.1.0")
        buildConfigField("boolean", "PUSH_ENABLED", hasFirebaseConfig.toString())
    }

    signingConfigs {
        create("release") {
            // A chave fica com a cliente desde o primeiro dia. Sem ela o Gradle
            // cai para a assinatura de debug e avisa, em vez de quebrar a build.
            val storePath = providers.gradleProperty("voz.keystore").orNull
            if (storePath != null && file(storePath).exists()) {
                storeFile = file(storePath)
                storePassword = providers.gradleProperty("voz.keystore.password").orNull
                keyAlias = providers.gradleProperty("voz.key.alias").orNull
                keyPassword = providers.gradleProperty("voz.key.password").orNull
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField(
                "String",
                "SERVER_URL",
                "\"${providers.gradleProperty("voz.server.debug").getOrElse("http://10.0.2.2:8080")}\""
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Distribuicao por link entrega o APK inteiro para todo mundo, sem a
            // separacao por aparelho que a loja faria. x86 e x86_64 so existem
            // para emulador, entao ficam de fora e o arquivo cai quase pela metade.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField(
                "String",
                "SERVER_URL",
                "\"${providers.gradleProperty("voz.server.release").getOrElse("https://api.seudominio.com.br")}\""
            )
            val release = signingConfigs.getByName("release")
            signingConfig = if (release.storeFile != null) release else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = false
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // O APK sai com a versao no nome: voz-0.4.1.apk. A build de teste leva
    // -debug no fim, para nunca ser confundida com a que vai no link. No
    // servidor ele continua publicado como voz.apk, o link fixo das pessoas.
    applicationVariants.all {
        val variant = this
        val suffix = if (variant.buildType.name == "release") "" else "-${variant.buildType.name}"
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "voz-${variant.versionName}$suffix.apk"
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    // collectAsStateWithLifecycle vive aqui, nao no lifecycle-runtime-ktx
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    // Nao usamos fragment em lugar nenhum, mas o firebase-messaging arrasta o
    // play-services-basement, que arrasta androidx.fragment 1.1.0. Essa versao
    // nao chama super.onRequestPermissionsResult, o que quebra o pedido de
    // permissao do microfone. Forcamos uma versao corrigida.
    implementation(libs.androidx.fragment)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.webrtc)
    implementation(libs.livekit.android)

    // A biblioteca entra sempre para o app compilar em qualquer maquina.
    // Sem google-services.json o Firebase nao inicializa, o app sobe igual
    // e so nao recebe push, que e o comportamento anunciado em BuildConfig.PUSH_ENABLED.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
}
