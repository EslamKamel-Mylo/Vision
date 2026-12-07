package com.mylo.vision.sample

/**
 * Default ClariVision server for the iOS test app's "Verify with Server": the Simulator reaches the Mac
 * at localhost. On a device, change it in the app to the Mac's Wi-Fi address (`make api` listens there).
 * Swift: `SampleConfigKt.defaultVerifyServerUrl`.
 */
public const val defaultVerifyServerUrl: String = "http://192.168.1.4:8000"
