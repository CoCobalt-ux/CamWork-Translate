package com.github.ahatem.qtranslate.core.usage

/** Принимает факт успешного перевода; реализация не должна задерживать выдачу результата. */
fun interface UsageActivity {
    fun recordSuccessfulTranslation()

    companion object {
        val NONE = UsageActivity {}
    }
}
