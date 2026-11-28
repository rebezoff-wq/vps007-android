package com.v2ray.ang.handler

import com.v2ray.ang.dto.CabinetError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RegistrationErrorTest {

    @Test
    fun mapsRegistrationErrors() {
        assertEquals(CabinetError.EMAIL_TAKEN, registrationError(400, """{"detail":"This email is already registered"}"""))
        assertEquals(CabinetError.EMAIL_REJECTED, registrationError(400, """{"detail":"Disposable email addresses are not allowed"}"""))
        assertEquals(CabinetError.EMAIL_REJECTED, registrationError(400, """{"detail":"This email address cannot be used for registration."}"""))
        assertEquals(CabinetError.REGISTRATION_CLOSED, registrationError(403, """{"detail":"Email auth is disabled"}"""))
        assertEquals(CabinetError.EMAIL_REJECTED, registrationError(422, null))
    }

    @Test
    fun otherCodesFallBack() {
        assertNull(registrationError(400, """{"detail":"Invalid test email password"}"""))
        assertNull(registrationError(429, null))
        assertNull(registrationError(500, null))
    }
}
