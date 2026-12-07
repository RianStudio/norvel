package app.rianstudio.norvel.client

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertEquals
import org.junit.Test

class TlsConnectionFailureTest {
    @Test
    fun connectivityFailuresDuringHandshakeReportOffline() {
        for (failure in listOf(EOFException(), SocketException(), SocketTimeoutException())) {
            assertEquals(R.string.client_offline, handshakeFailure(failure).messageResource())
        }
    }

    @Test
    fun certificateFailuresTakePrecedence() {
        val certificateFailure = CertificateException("Rejected leaf", SocketException())
        assertEquals(R.string.client_tls_error, handshakeFailure(certificateFailure).messageResource())
        assertEquals(R.string.client_tls_error, handshakeFailure(CertPathValidatorException()).messageResource())
        assertEquals(R.string.client_tls_error, SSLPeerUnverifiedException("Unexpected peer").messageResource())
    }

    @Test
    fun unknownTlsFailuresReportASecureConnectionError() {
        val failure = SSLException("Unclassified failure")
        assertEquals(R.string.client_secure_connection_error, failure.messageResource())
    }

    private fun handshakeFailure(cause: Throwable) =
        SSLHandshakeException("Handshake failed").apply { initCause(cause) }
}
