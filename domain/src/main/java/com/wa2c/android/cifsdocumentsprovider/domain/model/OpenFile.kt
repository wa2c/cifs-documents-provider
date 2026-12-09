package com.wa2c.android.cifsdocumentsprovider.domain.model

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * File being accessed.
 */
data class OpenFile(
    /** File URI */
    val uri: String,
    /** Package name of the app accessing the file. Null if unknown. */
    val callingPackage: String?,
)

/**
 * Coroutine context element holding the package name of the app calling the provider.
 */
class CallingPackageContext(
    val packageName: String?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CallingPackageContext>
}
