package io.github.johnfawkes.mediaservarrsync

import io.github.johnfawkes.mediaservarrsync.data.TokenCipher

object Fixtures {
    fun read(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("fixtures/$name.json")) { "missing fixture $name" }.readText()
}

/** Reversible stand-in for the Keystore cipher, which Robolectric doesn't provide. */
class FakeCipher : TokenCipher {
    override fun encrypt(plain: String) = "enc:" + plain.reversed()
    override fun decrypt(stored: String) = stored.takeIf { it.startsWith("enc:") }?.removePrefix("enc:")?.reversed()
}

/** Robolectric tests run with this instead of ServarrApp, which schedules
 *  background work on startup that a JVM test has no WorkManager for. */
class TestApplication : android.app.Application()
