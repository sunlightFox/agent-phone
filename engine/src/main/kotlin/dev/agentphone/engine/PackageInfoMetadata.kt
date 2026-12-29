package dev.agentphone.engine

import android.content.pm.PackageInfo
import dev.agentphone.engine.api.PackageIdentity
import java.util.zip.ZipFile

internal fun PackageInfo.readIdentity(): PackageIdentity {
    val signers = signingInfo?.apkContentsSigners.orEmpty()
    return PackageIdentity(
        packageName,
        longVersionCode,
        versionName,
        signers.map { PackageDigests.sha256(it.toByteArray()) }.toSet(),
    )
}

internal fun ZipFile.nativeAbis(): Set<String> {
    val abis = mutableSetOf<String>()
    val listing = entries()
    while (listing.hasMoreElements()) {
        val entry = listing.nextElement()
        if (!entry.isDirectory && entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
            val pieces = entry.name.split('/')
            if (pieces.size == 3 && pieces[1].isNotEmpty()) abis.add(pieces[1])
        }
    }
    return abis
}
