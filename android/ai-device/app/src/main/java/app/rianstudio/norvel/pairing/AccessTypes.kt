package app.rianstudio.norvel.pairing

internal enum class Scope(val wireName: String) {
    DEVICE_READ("device:read"),
    MEMORY_READ("memory:read"),
    MEMORY_WRITE("memory:write"),
    MEMORY_DELETE("memory:delete"),
}

internal enum class AccessError(val status: Int) {
    UNAUTHENTICATED(401),
    SESSION_EXPIRED(401),
    FORBIDDEN(403),
    REVOKED(403),
    PAIRING_EXPIRED(410),
    CONFLICT(409),
    SERVICE_STOPPED(503),
}

internal class AccessFailure(val error: AccessError) : Exception(error.name)
