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
            if (service == ProviderPreset.Custom || service == ProviderPreset.ChatGPT) {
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
            // The ChatGPT planner has no built-in list: OpenAI is asked for the account's models.
            val id = ProviderPreset.Gemini.choices(role).lastOrNull()?.id ?: "gpt-from-the-account"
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
        assertEquals("gpt-6.1-terra", open.planner)
        val kimi = drafts.switch(open, open.service(), ProviderPreset.Kimi)
        assertEquals(ProviderPreset.Kimi.planner, kimi.planner)
        val restored = drafts.switch(kimi.copy(guide = true), kimi.service(), ProviderPreset.Custom)
        assertEquals(custom.copy(guide = true), Profile.fromJson(restored.toJson()))
        assertEquals(original.copy(guide = true), drafts.switch(restored, restored.service(), ProviderPreset.Gemini))
    }

    @Test fun chatGptIsSeparateFromTheOpenAiKeyAndBringsItsOwnFastModel() {
        val first = Profile("everyday").onChatGpt(emptyList())
        assertEquals(ProviderPreset.ChatGPT, first.service())
        assertNotEquals(ProviderPreset.OpenAI.adapter, first.provider)
        assertEquals("gpt-6.1-terra" to "gpt-6-luna", first.planner to first.fast)
        assertTrue(first.text)
        val back = ProviderDrafts().switch(first, ProviderPreset.ChatGPT, ProviderPreset.Gemini)
        assertEquals(Prefs.DEFAULT_PLANNER to Prefs.DEFAULT_FAST, back.planner to back.fast)
        assertEquals(first, Profile.fromJson(JSONObject(first.toJson().toString())))
    }

    @Test fun onlyBuiltInChatGptDefaultsAdaptToTheAccountsModels() {
        val models = listOf(ModelChoice("x-large", "X"), ModelChoice("gpt-6.2-sol", "Sol"))
        val adapted = Profile("everyday").onChatGpt(models)
        assertEquals("gpt-6.2-sol" to "gpt-6.2-sol", adapted.planner to adapted.fast)
        assertEquals("x-large", Profile("everyday").onChatGpt(models.take(1)).planner)
        val picked = Profile("everyday").onChatGpt(emptyList()).copy(planner = "mine")
        assertEquals("mine", picked.withAvailableDefaults(models).planner)
        val key = Profile("k", provider = "openai", endpoint = ProviderPreset.OpenAI.base, planner = "gpt-6.1-terra")
        assertEquals(key, key.withAvailableDefaults(models))
    }

    @Test fun savedProfilesKeepTheirOlderModel() {
        val saved = Profile("mine", "Mine", provider = "anthropic", endpoint = ProviderPreset.Claude.base, planner = "claude-sonnet-4-6")
        assertEquals("claude-sonnet-4-6", Profile.fromJson(saved.toJson()).planner)
        assertTrue(ProviderPreset.Claude.choices(ModelRole.Planner).none { it.id == saved.planner })
    }
}
