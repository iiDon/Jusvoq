package app.jusvoq.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModelChoicesTest {
    @Test fun deletionLabelUsesTheSavedNameAndItsOwnTextDirection() {
        val saved = Profile("synthetic", "مساعد\u2069\u202e QA 2")
        val draft = saved.copy(name = "New name")
        assertEquals("\u2068مساعد QA 2\u2069", saved.deletionLabel())
        assertEquals("\u2068New name\u2069", draft.deletionLabel())
        assertEquals("مساعد\u2069\u202e QA 2", saved.name)
    }

    @Test fun pastedDirectionalControlsCannotCloseOrOverrideTheDisplayIsolate() {
        val id = "\u200f123/نسخة\u200cخاصة\u2069-\u202e2.0\u202c:alpha\u061c"
        val profile = ModelRole.Planner.select(Profile("test"), id)
        assertEquals("\u2066123/نسخة\u200cخاصة-2.0:alpha\u2069", displayIdentifier(profile.planner))
        assertEquals(id, profile.planner)
    }

    @Test fun isolateDisplayValuesWithoutChangingTheSelectedModel() {
        val id = "123/نسخة-2.0:alpha"
        val profile = ModelRole.Planner.select(Profile("test"), id)
        assertEquals("\u2066$id\u2069", displayIdentifier(profile.planner))
        assertEquals(id, profile.planner)
    }

    @Test fun knownProvidersOfferOnlyRelevantChoicesWithTheirExistingDefaults() {
        for (service in ProviderPreset.entries) {
            val choices = service.choices(ModelRole.Planner)
            if (service == ProviderPreset.Custom) {
                assertTrue(choices.isEmpty())
            } else {
                assertEquals(service.planner, choices.first().id)
                assertTrue(choices.size >= 2)
                assertTrue(choices.all { it.label.isNotBlank() && it.id.isNotBlank() })
                assertEquals(choices.size, choices.distinctBy { it.id }.size)
            }
            if (service != ProviderPreset.Gemini) {
                assertTrue(service.choices(ModelRole.Fast).isEmpty())
                assertTrue(service.choices(ModelRole.Live).isEmpty())
            }
        }
        val google = ProviderPreset.Gemini
        assertEquals(Prefs.DEFAULT_MODEL, google.choices(ModelRole.Live).first().id)
        assertEquals(Prefs.DEFAULT_FAST, google.choices(ModelRole.Fast).first().id)
        val live = google.choices(ModelRole.Live).map { it.id }
        assertTrue((google.choices(ModelRole.Planner) + google.choices(ModelRole.Fast)).none { it.id in live })
    }

    @Test fun roleLabelsAndIndependentSelectionsSurviveSavedProfiles() {
        val profile = Profile("one", "ملفي", model = "unknown-live", planner = "unknown-plan", fast = "unknown-fast")
        assertEquals(ModelRole.Live, profile.primaryRole())
        assertEquals(ModelRole.Planner, profile.copy(text = true).primaryRole())
        for (role in ModelRole.entries) {
            assertTrue(role.english.contains("model"))
            assertTrue(role.arabic.contains("نموذج"))
            val id = ProviderPreset.Gemini.choices(role).last().id
            val updated = role.select(profile, id)
            val saved = Profile.fromJson(JSONObject(updated.toJson().toString()))
            assertEquals(id, role.current(saved))
            assertEquals(profile, role.select(saved, role.current(profile)))
        }
    }

    @Test fun switchingRestoresCustomIdsAndEndpointsWithoutUndoingBehaviorEdits() {
        val drafts = ProviderDrafts()
        val original = Profile("one", "Personal", text = true, planner = "unlisted")
        val custom = drafts.switch(original, original.service(), ProviderPreset.Custom)
            .copy(endpoint = "https://example.org/v1", planner = "private/model-v2")
        val open = drafts.switch(custom, custom.service(), ProviderPreset.OpenAI)
        assertEquals(ProviderPreset.OpenAI.base, open.endpoint)
        assertEquals("gpt-4.1-mini", open.planner)
        val kimi = drafts.switch(open, open.service(), ProviderPreset.Kimi)
        assertEquals(ProviderPreset.Kimi.planner, kimi.planner)
        val restored = drafts.switch(kimi.copy(guide = true), kimi.service(), ProviderPreset.Custom)
        assertEquals(custom.copy(guide = true), Profile.fromJson(restored.toJson()))
        assertEquals(original.copy(guide = true), drafts.switch(restored, restored.service(), ProviderPreset.Gemini))
    }
}
