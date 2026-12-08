package com.rimon.pdf.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date

data class SigInfo(
    val name: String, val signer: String, val date: Date?, val reason: String,
    val valid: Boolean?, val coversWholeFile: Boolean, val error: String?
)

/**
 * Cryptographic PDF signatures (PKCS#7 detached, SHA-256 / RSA-2048), free, fully offline.
 * The key lives in a password-protected PKCS#12 file in the app's private storage.
 */
object DigitalSign {

    lateinit var dir: File
    private val ksFile get() = File(dir, "signing.p12")

    fun hasCertificate() = ksFile.exists()
    fun deleteCertificate() { ksFile.delete() }

    fun createSelfSigned(name: String, email: String, org: String, password: CharArray) {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val nb = X500NameBuilder(BCStyle.INSTANCE).addRDN(BCStyle.CN, name)
        if (org.isNotBlank()) nb.addRDN(BCStyle.O, org)
        if (email.isNotBlank()) nb.addRDN(BCStyle.EmailAddress, email)
        val subject = nb.build()
        val now = Date()
        val until = Date(now.time + 10L * 365 * 24 * 3600 * 1000)
        val builder = JcaX509v3CertificateBuilder(subject, BigInteger.valueOf(now.time), now, until, subject, kp.public)
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or KeyUsage.nonRepudiation))
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("rimonpdf", kp.private, password, arrayOf<Certificate>(cert))
        dir.mkdirs()
        ksFile.outputStream().use { ks.store(it, password) }
    }

    /** Import an existing .p12/.pfx certificate (e.g. from an organisation). Returns its subject name. */
    fun importP12(input: InputStream, password: CharArray): String {
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(input, password)
        val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) } ?: throw IllegalArgumentException("No private key in file")
        ks.getKey(alias, password) ?: throw IllegalArgumentException("Wrong password")
        dir.mkdirs()
        ksFile.outputStream().use { ks.store(it, password) }
        return subjectName((ks.getCertificate(alias) as X509Certificate))
    }

    private fun loadKey(password: CharArray): Pair<PrivateKey, Array<Certificate>> {
        val ks = KeyStore.getInstance("PKCS12")
        ksFile.inputStream().use { ks.load(it, password) }
        val alias = ks.aliases().toList().first { ks.isKeyEntry(it) }
        return (ks.getKey(alias, password) as PrivateKey) to ks.getCertificateChain(alias)
    }

    fun certificateName(password: CharArray): String = subjectName(loadKey(password).second[0] as X509Certificate)

    private fun subjectName(c: X509Certificate): String {
        val dn = c.subjectX500Principal.name
        return Regex("CN=([^,]+)").find(dn)?.groupValues?.get(1) ?: dn
    }

    /** Signs [src] and writes the signed PDF (incremental save) to [out]. */
    fun sign(src: File, out: OutputStream, password: CharArray, reason: String, location: String) {
        val (key, chain) = loadKey(password)
        val cert = chain[0] as X509Certificate
        PDDocument.load(src).use { doc ->
            val sig = PDSignature()
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
            sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
            sig.name = subjectName(cert)
            if (reason.isNotBlank()) sig.reason = reason
            if (location.isNotBlank()) sig.location = location
            sig.signDate = Calendar.getInstance()
            doc.addSignature(sig, SignatureInterface { content -> cms(content, key, chain) })
            doc.saveIncremental(out)
        }
    }

    private fun cms(content: InputStream, key: PrivateKey, chain: Array<Certificate>): ByteArray {
        val gen = CMSSignedDataGenerator()
        val cert = chain[0] as X509Certificate
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(key)
        gen.addSignerInfoGenerator(JcaSignerInfoGeneratorBuilder(JcaDigestCalculatorProviderBuilder().build()).build(signer, cert))
        gen.addCertificates(JcaCertStore(chain.toList()))
        return gen.generate(CMSProcessableByteArray(content.readBytes()), false).encoded
    }

    /** Lists signatures and checks each one cryptographically. */
    fun verify(file: File): List<SigInfo> {
        val bytes = file.readBytes()
        return PDDocument.load(file).use { doc ->
            doc.signatureDictionaries.map { sig ->
                try {
                    val br = sig.byteRange
                    val covers = br.size == 4 && br[2] + br[3] == bytes.size
                    val signed = CMSSignedData(CMSProcessableByteArray(sig.getSignedContent(bytes)), sig.getContents(bytes))
                    val si = signed.signerInfos.signers.first()
                    val holder = (signed.certificates.getMatches(null) as Collection<*>)
                        .filterIsInstance<X509CertificateHolder>().first { si.sid.match(it) }
                    val ok = si.verify(JcaSimpleSignerInfoVerifierBuilder().build(holder))
                    val cn = Regex("CN=([^,]+)").find(holder.subject.toString())?.groupValues?.get(1) ?: holder.subject.toString()
                    SigInfo(sig.name ?: cn, cn, sig.signDate?.time, sig.reason ?: "", ok, covers, null)
                } catch (e: Exception) {
                    SigInfo(sig.name ?: "?", "", sig.signDate?.time, sig.reason ?: "", null, false, e.message)
                }
            }
        }
    }
}
