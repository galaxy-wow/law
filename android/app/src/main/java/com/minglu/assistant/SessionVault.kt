package com.minglu.assistant

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Only a bearer token is cached. Server identity is checked at every process start. */
internal class SessionVault(context: Context, private val origin: String) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "identity-v2"))
    private val vault by lazy { Vault("minglu.session.v2") }
    fun read(): String? {
        if (!file.baseFile.exists()) return null
        return vault.open(origin, file.readFully()).decodeToString()
    }
    fun replace(token: String?) {
        if (token == null) { file.delete(); return }
        val bytes = vault.seal(origin, token.encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}
