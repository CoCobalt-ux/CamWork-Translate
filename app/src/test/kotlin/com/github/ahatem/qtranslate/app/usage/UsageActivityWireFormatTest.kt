package com.github.ahatem.qtranslate.app.usage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsageActivityWireFormatTest {
    @Test
    fun `только подтверждение рабочего события отмечает доставку`() {
        assertTrue(isAcceptedUsageActivityReply("""{"ok":true,"mode":"production","day":"2026-12-10","duplicate":false}"""))
        assertTrue(isAcceptedUsageActivityReply("""{"ok":true,"mode":"production","day":"2026-12-10","duplicate":true}"""))
        assertFalse(isAcceptedUsageActivityReply("""{"ok":true,"mode":"test","day":"2026-12-10","duplicate":false}"""))
        assertFalse(isAcceptedUsageActivityReply("""{"ok":true,"mode":"production","service":"camwork-usage"}"""))
        assertFalse(isAcceptedUsageActivityReply("<html>Войдите в аккаунт</html>"))
        assertFalse(isAcceptedUsageActivityReply("""{"ok":false,"error":"storage_unavailable"}"""))
    }

    @Test
    fun `запрос включает обязательную версию протокола и только разрешённые поля`() {
        val event = UsageActivityEvent("7439ca8c-d92b-4464-96ab-d71b6761657f", "2026-12-10", "1.2.17")
        val payload = Json.parseToJsonElement(encodeUsageActivityEvent(event)).jsonObject
        assertEquals(setOf("installationId", "day", "appVersion", "schemaVersion"), payload.keys)
        assertEquals(1, payload.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals(event.installationId, payload.getValue("installationId").jsonPrimitive.content)
    }

    @Test
    fun `адрес отправки ограничен опубликованным HTTPS приёмником Google`() {
        val client = io.ktor.client.HttpClient(io.ktor.client.engine.cio.CIO)
        try {
            listOf("http://script.google.com/macros/s/id/exec", "https://example.com/macros/s/id/exec",
                "https://script.google.com/macros/s/id/dev").forEach { endpoint ->
                assertFailsWith<IllegalArgumentException> { AppsScriptUsageSender(client, endpoint) }
            }
            AppsScriptUsageSender(client, "https://script.google.com/macros/s/valid-id/exec")
        } finally {
            client.close()
        }
    }
}
