# The separate test APK contains TestScopeImpl : AbstractCoroutine : JobSupport.
# Its toString override is invisible to the host optimizer. A direct reference
# to AbstractCoroutine.toString() alone lets R8 finalize the inherited method.
-keepclassmembers,allowobfuscation class kotlinx.coroutines.JobSupport {
    public java.lang.String toString();
}
