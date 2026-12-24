package me.laumss.docucraft

import com.facebook.react.ReactPackage
import com.facebook.react.bridge.ReactApplicationContext

class PrintLayoutPackage : ReactPackage {
    override fun createNativeModules(reactContext: ReactApplicationContext) =
        listOf(PrintLayoutModule(reactContext))

    override fun createViewManagers(reactContext: ReactApplicationContext) =
        listOf(HardcopySurfaceViewManager())
}
