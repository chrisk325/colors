# JNI entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
