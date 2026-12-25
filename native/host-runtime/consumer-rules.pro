-keep class com.deqin.inout.host.android.HostBridge { public *; }
-keep class com.deqin.inout.host.android.SessionBridge { public *; }
-keep class com.deqin.inout.host.android.UpdateBridge { public *; }
-keep class com.deqin.inout.host.core.** { *; }
-keep class com.deqin.inout.host.android.HostConfiguration { *; }
-keep class com.deqin.inout.host.android.PrinterCheckBridge { public *; }
-keep class com.deqin.inout.host.android.PrinterTestRequest { *; }
-keep class com.deqin.inout.host.android.PrinterTestEvidence { *; }
-keep class com.deqin.inout.host.android.PrinterDiscoveryBridge { public *; }
-keep class com.deqin.inout.host.android.DevicePrintBridge { public *; }
-keep class com.deqin.inout.host.printing.PrinterDiscoverySnapshot { *; }
-keep class com.deqin.inout.host.printing.PrinterDiscoveryCandidate { *; }
-keep class com.deqin.inout.host.printing.PrinterCapabilities { *; }
# Retain the API 34 framework callbacks for builds targeting older Android versions.
-keepclassmembers class com.deqin.inout.host.android.NsdPrinterDiscovery$* {
    public void onResolutionStopped(android.net.nsd.NsdServiceInfo);
    public void onStopResolutionFailed(android.net.nsd.NsdServiceInfo,int);
}
