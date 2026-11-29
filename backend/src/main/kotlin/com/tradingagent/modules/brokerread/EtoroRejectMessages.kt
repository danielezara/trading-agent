package com.tradingagent.modules.brokerread

/** Traduce codici/messaggi eToro in testo leggibile per la console. */
object EtoroRejectMessages {
    fun describe(reason: String?, detail: String? = null): String {
        val code = reason?.trim().orEmpty()
        val msg = detail?.trim().orEmpty()
        val mapped = when {
            code.equals("ERR_609", ignoreCase = true) || code == "609" ->
                "Parametro fuori range (spesso SL/TP o importo non valido per lo strumento)"
            code.equals("ERR_0", ignoreCase = true) || code == "0" ->
                "Nessun errore numerico (verificare settlement)"
            code.equals("AmountTooLow", ignoreCase = true) ->
                "Importo sotto il minimo consentito"
            code.equals("LEVERAGE", ignoreCase = true) ->
                "Leverage non consentito (solo 1×)"
            code.equals("AMOUNT", ignoreCase = true) ->
                "Importo non accettabile"
            code.equals("INSTRUMENT", ignoreCase = true) ->
                "Instrument id non valido"
            code.equals("KEYS_MISSING", ignoreCase = true) ->
                "Chiavi Demo mancanti"
            code.equals("EXISTING_POSITION", ignoreCase = true) ->
                "Posizione già presente: non riaprire"
            code.equals("ALREADY_ATTEMPTED", ignoreCase = true) ->
                "Ordine già tentato in questa sessione"
            code.equals("NOT_BOT_POSITION", ignoreCase = true) ->
                "Chiusura negata: non è una posizione aperta dal bot"
            code.equals("NO_POSITION", ignoreCase = true) ->
                "Ordine senza posizione creata"
            code.equals("CANCELLED", ignoreCase = true) ->
                "Ordine cancellato"
            code.equals("ORDER_4", ignoreCase = true) || code.startsWith("ORDER_") ->
                "Ordine rifiutato dal broker"
            code.equals("TRANSPORT", ignoreCase = true) ->
                "Errore di rete verso eToro"
            code.equals("RATE_MISSING", ignoreCase = true) ->
                "Manca il cambio EUR/USD per calcolare l'importo"
            code.equals("KILL_SWITCH", ignoreCase = true) ->
                "Kill switch attivo: trading bloccato"
            code.equals("PORTFOLIO_STOP", ignoreCase = true) ->
                "Stop di portafoglio: perdita oltre soglia"
            code.isBlank() -> null
            else -> null
        }
        return when {
            mapped != null && msg.isNotBlank() && !msg.equals(mapped, ignoreCase = true) ->
                "$mapped · $msg"
            mapped != null -> mapped
            msg.isNotBlank() -> msg
            code.isNotBlank() -> code
            else -> "Motivo non disponibile"
        }
    }
}
