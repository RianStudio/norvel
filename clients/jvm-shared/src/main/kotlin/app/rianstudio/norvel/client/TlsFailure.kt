package app.rianstudio.norvel.client

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

internal enum class TlsFailure { CERTIFICATE, NETWORK, NEGOTIATION }

internal fun SSLException.kind(): TlsFailure {
    val causes = mutableSetOf<Throwable>()
    var cause: Throwable? = this
    while (cause != null && causes.add(cause)) {
        cause = cause.cause
    }
    return when {
        causes.any { it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException } ->
            TlsFailure.CERTIFICATE
        causes.any { it is EOFException || it is SocketException || it is SocketTimeoutException } ->
            TlsFailure.NETWORK
        else -> TlsFailure.NEGOTIATION
    }
}
