# PDFium loads parts of the renderer through JNI. Keep its bridge classes in a minified release.
-keep class com.shockwave.** { *; }

# PDFBox declares optional JCenter-only JPEG2000 codec. PDF Pro uses platform
# PDFium rendering for page previews and never encodes JPX; preserve native viewer.
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder
