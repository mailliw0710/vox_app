// O plugin do Firebase so entra no classpath quando o google-services.json
// existe. Declarado no bloco plugins abaixo, o Gradle era obrigado a resolve-lo
// em toda build, inclusive nas que nao tem Firebase nenhum, e uma falha de rede
// nesse download derrubava um build que nem precisava dele.
buildscript {
    if (File(rootDir, "app/google-services.json").exists()) {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            // Versao fixada aqui porque o bloco buildscript e avaliado antes
            // do catalogo de versoes existir.
            classpath("com.google.gms:google-services:4.4.2")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.paparazzi) apply false
}
