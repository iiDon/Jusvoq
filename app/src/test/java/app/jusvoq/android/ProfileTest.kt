package app.jusvoq.android

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProfileTest {
    @Test fun profileRoundTripRetainsControlsAndRouting() {
        for (reply in Reply.entries) {
            val profile = Profile(
                id = "custom", name = "دليل سريع", guide = true, drawing = false, reply = reply,
                provider = "openai", endpoint = "https://example.org/v1", planner = "text-model",
                text = true, vision = false
            )
            val saved = profile.toJson()
            assertEquals(profile, Profile.fromJson(JSONObject(saved.toString())))
            assertFalse(saved.has("apiKey"))
            assertFalse(saved.has("providerKey"))
            assertFalse(saved.has("remember"))
        }
    }

    @Test fun presetDoesNotCountAsUserProfile() {
        assertFalse(Profile("everyday").custom)
    }
}
