package com.okey101.assistant.model

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object ProfileFiles {
    private val confirmedName = Regex("""tpl_confirmed_-?\d+_(?:[KSMY](?:[1-9]|1[0-3])|OKEY|SAHTE)\.png""")

    fun key(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        return "p-" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun isConfirmedTemplate(name: String): Boolean = confirmedName.matches(name)

    fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
        val parent = checkNotNull(target.parentFile)
        val staging = Files.createTempFile(parent.toPath(), ".profile-", ".tmp")
        try {
            FileOutputStream(staging.toFile()).use { stream ->
                write(stream)
                stream.fd.sync()
            }
            Files.move(staging, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staging)
        }
    }
}
