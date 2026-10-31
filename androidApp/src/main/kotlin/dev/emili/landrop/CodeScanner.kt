package dev.emili.landrop

import android.content.Context
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Google code scanner (Play services): its own camera UI, no CAMERA permission for us.
 * https://developers.google.com/ml-kit/vision/barcode-scanning/code-scanner
 */
object CodeScanner {
    /** Calls [onResult] with the QR text, [onError] with a message; nothing on user cancel. */
    fun scan(context: Context, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        scanner.startScan()
            .addOnSuccessListener { barcode -> barcode.rawValue?.let(onResult) ?: onError("Empty QR code") }
            .addOnFailureListener { e ->
                if ((e as? MlKitException)?.errorCode == MlKitException.UNAVAILABLE) {
                    // Module still downloading: request it and ask the user to retry
                    ModuleInstall.getClient(context).installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
                    onError("The scanner is being downloaded by Google Play services. Try again in a moment.")
                } else {
                    onError("Scanner failed: ${e.message}")
                }
            }
    }
}
