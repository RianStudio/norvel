package app.rianstudio.norvel.client

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.security.cert.CertificateException

internal class RelayProfile(
    val name: String,
    val origin: URI,
    val deviceLeaf: TrustedLeaf,
    val relay: URI,
    val relayLeaf: TrustedLeaf?,
    val token: String,
) {
    companion object {
        private val keys = setOf("name", "device_origin", "device_certificate", "relay_origin", "relay_certificate", "client_token")

        fun read(input: InputStream): RelayProfile {
            val json = input.readBounded(48 * 1024).decodeToString(throwOnInvalidSequence = true)
            val fields = mutableMapOf<String, String>()
            JsonReader(StringReader(json)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(key in keys && key !in fields && reader.peek() == JsonToken.STRING)
                    fields[key] = reader.nextString()
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            val name = requireNotNull(fields["name"])
            require(name.isNotBlank() && name.length <= 64 && name.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
            val origin = requireNotNull(deviceOrigin(requireNotNull(fields["device_origin"])))
            val relay = URI.create(requireNotNull(fields["relay_origin"]))
            require(relay.scheme == "https" && relay.host != null && relay.rawUserInfo == null &&
                relay.rawPath in listOf("", "/") && relay.rawQuery == null && relay.rawFragment == null &&
                (relay.port == -1 || relay.port in 1..65535))
            val token = requireNotNull(fields["client_token"])
            require(shortSecret.matches(token))
            fun leaf(field: String) = fields[field]?.byteInputStream()?.use(TrustedLeaf::read)
            val device = leaf("device_certificate") ?: throw CertificateException("Missing device certificate")
            return RelayProfile(name, origin, device, relay, leaf("relay_certificate"), token)
        }
    }
}
