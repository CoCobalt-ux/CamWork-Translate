package com.github.ahatem.qtranslate.app.usage

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/** Apps Script перенаправляет ответ ContentService на одноразовый адрес Google. */
internal class AppsScriptUsageSender(private val client: HttpClient, private val endpoint: String) {
    init {
        val uri = URI(endpoint)
        require(uri.scheme == "https" && uri.host == "script.google.com" &&
            uri.path.matches(Regex("/macros/s/[A-Za-z0-9_-]+/exec")) && uri.userInfo == null) {
            "Не указан корректный адрес приёмника Apps Script"
        }
    }

    suspend operator fun invoke(event: UsageActivityEvent): Boolean {
        var response = client.post(endpoint) {
            contentType(ContentType.Application.Json)
            setBody(encodeUsageActivityEvent(event))
        }
        if (response.status.value in 301..303) {
            val redirect = response.headers[HttpHeaders.Location] ?: return false
            val uri = runCatching { URI(redirect) }.getOrNull() ?: return false
            if (uri.scheme != "https" || uri.host != "script.googleusercontent.com" || uri.userInfo != null) return false
            response = client.get(redirect)
        }
        if (response.status.value != 200) return false
        return isAcceptedUsageActivityReply(response.bodyAsText())
    }
}

private val usageEventJson = Json { encodeDefaults = true }

// Версия протокола обязательна на сервере, хотя в Kotlin у неё есть значение по умолчанию.
internal fun encodeUsageActivityEvent(event: UsageActivityEvent): String = usageEventJson.encodeToString(event)

/** Ответ диагностики или тестового deployment не подтверждает рабочий учёт. */
internal fun isAcceptedUsageActivityReply(body: String): Boolean = runCatching {
    val reply = Json.parseToJsonElement(body).jsonObject
    reply["ok"]?.jsonPrimitive?.booleanOrNull == true &&
        reply["mode"]?.jsonPrimitive?.content == "production" &&
        reply["duplicate"]?.jsonPrimitive?.booleanOrNull != null &&
        reply["day"]?.jsonPrimitive?.content?.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) == true
}.getOrDefault(false)
