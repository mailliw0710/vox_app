# WebRTC chama de volta do lado nativo por nome, entao nada aqui pode ser
# renomeado nem removido.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# kotlinx.serialization. As classes $$serializer sao geradas pelo compilador e
# referenciadas pelo codigo gerado, nao pelo nosso. Sem a regra abaixo o
# resultado depende de detalhe interno do R8, e a falha so apareceria em
# runtime, na primeira chamada ao servidor, ja com o APK na mao do usuario.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keep,includedescriptorclasses class br.com.voz.**$$serializer { *; }
-keepclassmembers class br.com.voz.** {
    *** Companion;
}
-keepclasseswithmembers class br.com.voz.** {
    kotlinx.serialization.KSerializer serializer(...);
}
