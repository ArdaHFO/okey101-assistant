# Okey 101 Asistan — ProGuard kuralları (release derlemesi için)
# Debug derlemesi bu dosyayı kullanmaz; release'te minify kapalı olduğundan
# şimdilik ek kural gerekmiyor. Minify açılırsa ML Kit / org.json için
# keep kuralları buraya eklenmelidir.

-keep class com.google.mlkit.** { *; }
-keep class org.json.** { *; }
