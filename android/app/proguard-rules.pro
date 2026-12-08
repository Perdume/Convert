# PdfBox-Android: 쓰지 않는 선택 기능(JPEG2000, 인증서 기반 암호)의 클래스 경고 무시
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
# PdfBox는 글꼴·인코딩 자료를 이름으로 찾는다
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
