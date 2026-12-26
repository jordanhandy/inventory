package com.inventory.app.ui.about

import android.content.res.AssetManager

sealed interface Terms {
    data class Text(val asset: String) : Terms
    data class Web(val url: String) : Terms
}

/** [groups] are the Maven groups this entry covers, including their subgroups. */
class ThirdParty(val name: String, val license: String, val terms: Terms, val groups: List<String> = emptyList())

private const val APACHE = "Apache License 2.0"
private const val OFL = "SIL Open Font License 1.1"
private const val BUNDLED = "licenses/bundled"
private val APACHE_TEXT = Terms.Text("licenses/apache-2.0.txt")

private fun apache(name: String, vararg groups: String) = ThirdParty(name, APACHE, APACHE_TEXT, groups.toList())

/** License names come from the published POM of each library. A test checks that every direct dependency is here. */
val THIRD_PARTY: List<ThirdParty> = listOf(
    apache("Accompanist", "com.google.accompanist"),
    apache("AndroidX and Jetpack Compose", "androidx"),
    apache("Apache Commons Net", "commons-net"),
    apache("AutoValue annotations", "com.google.auto.value"),
    ThirdParty("Bouncy Castle", "MIT License", Terms.Text("licenses/bouncycastle.txt"), listOf("org.bouncycastle")),
    ThirdParty("Bricolage Grotesque", OFL, Terms.Text("licenses/bricolage-ofl.txt")),
    apache("Coil", "io.coil-kt"),
    apache("Error Prone annotations", "com.google.errorprone"),
    apache("Firebase components and Google DataTransport", "com.google.firebase", "com.google.android.datatransport"),
    ThirdParty(
        "Google ML Kit (Gemini Nano)", "ML Kit Terms of Service",
        Terms.Web("https://developers.google.com/ml-kit/terms"), listOf("com.google.mlkit"),
    ),
    ThirdParty(
        "Google Play services", "Android Software Development Kit License",
        Terms.Web("https://developer.android.com/studio/terms.html"), listOf("com.google.android.gms"),
    ),
    apache("Gson", "com.google.code.gson"),
    apache("Guava", "com.google.guava"),
    ThirdParty("IBM Plex", OFL, Terms.Text("licenses/plex-ofl.txt")),
    apache("J2ObjC annotations", "com.google.j2objc"),
    apache("Jansi", "org.fusesource.jansi"),
    apache("javax.inject", "javax.inject"),
    apache("JSpecify", "org.jspecify"),
    apache("Kotlin, coroutines, serialization and kotlinx-io", "org.jetbrains"),
    apache("Ktor", "io.ktor"),
    ThirdParty("libyuv (in CameraX)", "BSD 3-Clause License", Terms.Text("licenses/libyuv.txt")),
    apache("LiteRT and LiteRT-LM", "com.google.ai.edge"),
    ThirdParty("MBassador", "MIT License", Terms.Text("licenses/mbassador.txt"), listOf("net.engio")),
    apache("OkHttp and Okio", "com.squareup"),
    ThirdParty("Public Suffix List (in OkHttp)", "Mozilla Public License 2.0", Terms.Web("https://mozilla.org/MPL/2.0/")),
    ThirdParty("SLF4J", "MIT License", Terms.Text("licenses/slf4j.txt"), listOf("org.slf4j")),
    apache("smbj and ASN.1", "com.hierynomus"),
    apache("Typesafe Config", "com.typesafe"),
    apache("ZXing", "com.google.zxing"),
)

/** Notices for the code inside prebuilt libraries. The build copies them out of the libraries. */
fun bundledNotices(assets: AssetManager): List<ThirdParty> = assets.list(BUNDLED).orEmpty().sorted().map {
    ThirdParty(it.removeSuffix(".txt"), "Notices for included code", Terms.Text("$BUNDLED/$it"))
}

fun readLicense(assets: AssetManager, asset: String): List<String> = assets.open(asset).bufferedReader().use { it.readLines() }
