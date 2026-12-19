# AllFiles R8 rules.
# Phase 1 libraries (AndroidX, Compose, Room, Coil, commonmark) ship their own consumer rules.
# Later phases add rules for Apache POI, Jackcess, archive libraries, Firebase, etc.

# Keep line numbers so crash stack traces are readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# commonmark loads nothing by reflection, but keep its extension entry points stable.
-keep class org.commonmark.ext.gfm.tables.TablesExtension { *; }

# ---------------------------------------------------------------- Apache POI (Office files)
# From the poi-on-android sample app. POI loads many classes by reflection (XML schemas, formula functions).
-optimizations !field/*,!class/merging/*,*
-mergeinterfacesaggressively
-dontwarn org.apache.**
-dontwarn org.openxmlformats.schemas.**
-dontwarn org.etsi.**
-dontwarn org.w3.**
-dontwarn com.microsoft.schemas.**
-dontwarn com.graphbuilder.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-dontwarn org.slf4j.impl.**
-dontwarn java.awt.**
-dontwarn net.sf.saxon.**
-dontwarn org.apache.batik.**
-dontwarn org.apache.logging.log4j.**
-dontnote org.apache.**
-dontnote org.openxmlformats.schemas.**
-dontnote org.etsi.**
-dontnote org.w3.**
-dontnote com.microsoft.schemas.**
-dontnote com.graphbuilder.**
-keeppackagenames org.apache.poi.ss.formula.function
-keep,allowoptimization,allowobfuscation class org.apache.logging.log4j.** { *; }
-keep,allowoptimization class org.apache.commons.compress.archivers.zip.** { *; }
-keep,allowoptimization class org.apache.poi.** { *; }
-keep,allowoptimization class org.apache.xmlbeans.** { *; }
-keep,allowoptimization class org.openxmlformats.schemas.** { *; }
-keep,allowoptimization class com.microsoft.schemas.** { *; }
-keep class com.fasterxml.aalto.** { *; }
-keep class org.apache.poi.javax.xml.stream.** { *; }
-keep class schemaorg_apache_xmlbeans.** { *; }

# ---------------------------------------------------------------- Jackcess (Access databases)
-dontwarn com.healthmarketscience.jackcess.**
-keep class com.healthmarketscience.jackcess.** { *; }
-dontwarn org.apache.commons.logging.**
-keep class org.apache.commons.logging.** { *; }

# ---------------------------------------------------------------- PDF fragments created by name
-keep class com.allfiles.app.ui.viewers.pdf.PlainPdfFragment { <init>(); }
-keep class com.allfiles.app.ui.viewers.pdf.EditPdfFragment { <init>(); }

# ---------------------------------------------------------------- PdfBox-Android (PDF pages, text, pictures)
-dontwarn com.gemalto.jp2.**
-dontwarn com.tom_roush.pdfbox.filter.JPXFilter
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }

# ---------------------------------------------------------------- Tesseract (OCR): its native code looks classes up by name
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
