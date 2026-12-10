package com.nuvio.app.features.pccompanion

internal expect object PcCompanionStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String?)
}
