package com.simaigateway.companion.lab

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/**
 * Talks to THIS phone's own adb daemon (Wireless debugging) so the app can start the shell-uid
 * audio helper without a PC. Pair once with the 6-digit code; afterwards just connect + run.
 */
class SelfAdb private constructor(private val appContext: Context) : AbsAdbConnectionManager() {

    private val keyFile = File(appContext.filesDir, "adb_key.pk8")
    private val certFile = File(appContext.filesDir, "adb_cert.der")
    private var privateKey: PrivateKey
    private var certificate: Certificate

    init {
        try {
            Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1)
        } catch (_: Throwable) { }
        setApi(Build.VERSION.SDK_INT)
        if (keyFile.exists() && certFile.exists()) {
            privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            certificate = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
        } else {
            val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
            val kp = kpg.generateKeyPair()
            val subject = X500Name("CN=DialoSelfAdb")
            val now = System.currentTimeMillis()
            val holder = JcaX509v3CertificateBuilder(
                subject, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L),
                subject, kp.public
            ).build(JcaContentSignerBuilder("SHA512withRSA").build(kp.private))
            certificate = JcaX509CertificateConverter().getCertificate(holder)
            privateKey = kp.private
            keyFile.writeBytes(kp.private.encoded)
            certFile.writeBytes(certificate.encoded)
        }
    }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
    override fun getDeviceName(): String = "Dialo"

    companion object {
        @Volatile private var instance: SelfAdb? = null
        fun get(context: Context): SelfAdb =
            instance ?: synchronized(this) { instance ?: SelfAdb(context.applicationContext).also { instance = it } }

        /** The one-line shell command that launches the persistent audio helper. */
        // setsid detaches the helper from the adb session so it survives the connection closing.
        const val START_HELPER_CMD =
            "setsid nohup sh -c 'CLASSPATH=\$(pm path com.simaigateway.companion | cut -d: -f2) " +
                "exec app_process / com.simaigateway.companion.lab.ShellAudioProbe serve' " +
                "> /data/local/tmp/helper.log 2>&1 < /dev/null & sleep 1; echo started"
    }
}
