package br.com.auroraia.assistente

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

private object VoiceTiming {
    // Janelas centralizadas para evitar diferenças acidentais entre os fluxos.
    const val COMMAND_MINIMUM_MS = 1500L
    const val COMMAND_POSSIBLY_COMPLETE_MS = 4500L
    const val COMMAND_COMPLETE_MS = 7000L

    const val CHOICE_MINIMUM_MS = 2500L
    const val CHOICE_POSSIBLY_COMPLETE_MS = 6000L
    const val CHOICE_COMPLETE_MS = 9000L

    // Ditado longo: usa a janela ampla que existia na implementação anterior.
    const val DICTATION_MINIMUM_MS = 5000L
    const val DICTATION_POSSIBLY_COMPLETE_MS = 10000L
    const val DICTATION_COMPLETE_MS = 15000L

    const val AUTO_RETRY_DELAY_MS = 850L
    const val AFTER_TTS_DELAY_MS = 350L
}

private data class ContactPhone(val number: String, val label: String, val isPrimary: Boolean)
private data class ContactChoice(val name: String, val phones: List<ContactPhone>)

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private var speechRecognizer: SpeechRecognizer? = null
    private var speechSessionId = 0
    private var conversationAutoListen = false
    private var recognitionRetryCount = 0
    private var ttsGeneration = 0L
    private var tts: TextToSpeech? = null
    private lateinit var statusText: TextView
    private lateinit var commandText: TextView
    private lateinit var listenButton: Button
    private lateinit var finishMessageButton: Button
    private lateinit var keyguardManager: KeyguardManager
    private var awaitingWhatsAppProfileChoice = false
    private var awaitingWazeDestination = false
    private var awaitingWazeConfirmation = false
    private var pendingWazeDestination: String? = null
    private var whatsappProfileChoiceRetries = 0
    private var pendingDialContactName: String? = null
    private var awaitingCallConfirmation = false
    private var pendingCallNumber: String? = null
    private var pendingCallName: String? = null
    private var awaitingCallChoice = false
    private var callChoices: List<ContactChoice> = emptyList()
    private var awaitingPhoneChoice = false
    private var pendingPhoneChoices: List<ContactPhone> = emptyList()
    private var awaitingMessageContactChoice = false
    private var awaitingMessageRecipientRetry = false
    private var messageContactChoices: List<ContactChoice> = emptyList()
    private var awaitingMessageDictation = false
    private var pendingMessageDraft = StringBuilder()
    private var pendingMessageRecipientName: String? = null
    private var pendingMessageRecipientNumber: String? = null
    private var pendingMessageWhatsAppPackage: String? = null
    private var pendingMessageProfileIndex: Int? = null
    private lateinit var localQwen: LocalQwenAssistant

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        localQwen = LocalQwenAssistant(this)
        localQwen.preload()
        tts = TextToSpeech(this, this)
        buildInterface()
        updateStatus("Pronto. Toque no microfone e diga um comando.")
    }

    private fun buildInterface() {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            setBackgroundColor(0xFF0B1220.toInt())
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        header.addView(TextView(this).apply {
            text = "AURORA IA"
            textSize = 29f
            setTextColor(0xFF72D9E8.toInt())
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }, matchWrap())
        header.addView(TextView(this).apply {
            text = "Sua assistente pessoal"
            textSize = 15f
            setTextColor(0xFFB9C8D8.toInt())
            gravity = Gravity.CENTER
        }, matchWrap())

        val statusPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF17283A.toInt())
                cornerRadius = dp(14).toFloat()
            }
        }
        statusText = TextView(this).apply {
            text = "Pronta para receber comandos"
            textSize = 14f
            setTextColor(0xFFD4E5F0.toInt())
            gravity = Gravity.CENTER
        }
        statusPanel.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        commandText = TextView(this).apply {
            text = "Toque no microfone e diga o que precisa."
            textSize = 14f
            setTextColor(0xFFB9C8D8.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
        }

        listenButton = Button(this).apply {
            text = "🎙  FALAR COM A AURORA"
            textSize = 17f
            isAllCaps = false
            setTextColor(0xFF061522.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF62D5E3.toInt())
            minHeight = dp(66)
            setOnClickListener { startListening() }
        }

        finishMessageButton = Button(this).apply {
            text = "Concluir ditado e revisar"
            textSize = 15f
            isAllCaps = false
            visibility = android.view.View.GONE
            setOnClickListener { finishMessageDictation() }
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val whatsappButton = Button(this).apply {
            text = "WhatsApp"
            textSize = 15f
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF176B78.toInt())
            minHeight = dp(58)
            setOnClickListener { handleCommand("abrir WhatsApp") }
        }
        val wazeButton = Button(this).apply {
            text = "Waze"
            textSize = 15f
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF345A91.toInt())
            minHeight = dp(58)
            setOnClickListener { handleCommand("abrir Waze") }
        }
        actions.addView(whatsappButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(5)
        })
        actions.addView(wazeButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(5)
        })

        val settingsButton = Button(this).apply {
            text = "⚙  Configurações"
            textSize = 14f
            isAllCaps = false
            setTextColor(0xFFD8E8F2.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF26384C.toInt())
            minHeight = dp(52)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }

        val safety = TextView(this).apply {
            text = "PROTEÇÃO PERMANENTE  •  Aplicativos bancários bloqueados  •  Sem desbloqueio do aparelho  •  Sem envio automático"
            textSize = 11f
            setTextColor(0xFF83D9B5.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(12), dp(6), dp(2))
        }

        outer.addView(header, matchWrap())
        outer.addView(statusPanel, matchWrap())
        outer.addView(commandText, matchWrap())
        outer.addView(listenButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        outer.addView(finishMessageButton, matchWrap())
        outer.addView(actions, matchWrap())
        outer.addView(settingsButton, matchWrap())
        outer.addView(safety, matchWrap())

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(outer)
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun startListening() {
        val settings = getSharedPreferences("aurora_settings", MODE_PRIVATE)
        if (!settings.getBoolean("voice_commands_enabled", true)) {
            updateStatus("Comandos por voz desativados nas configurações.")
            return
        }
        if (keyguardManager.isKeyguardLocked) {
            updateStatus("Ação bloqueada: desbloqueie o aparelho pelos meios normais do Android.")
            speak("Por segurança, desbloqueie o aparelho antes de usar a Aurora.")
            return
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateStatus("O reconhecimento de fala não está disponível neste aparelho.")
            return
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
            return
        }

        // Cada escuta recebe um identificador. Resultados atrasados de uma sessão
        // anterior não podem sobrescrever a escolha atual nem disparar comandos.
        speechSessionId++
        val activeSessionId = speechSessionId
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { updateStatus("Estou ouvindo…") }
            override fun onBeginningOfSpeech() { updateStatus("Pode continuar falando.") }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { updateStatus("Processando seu comando…") }
            override fun onError(error: Int) {
                if (activeSessionId != speechSessionId) return
                // Ausência de fala não é uma pergunta malformada. Durante a conversa
                // automática, silêncio e ausência de correspondência apenas reabrem a escuta.
                if (!hasPendingVoiceChoice() && conversationAutoListen &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                     error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                     error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                    recognitionRetryCount++
                    updateStatus("Aguardando sua próxima pergunta…")
                    window.decorView.postDelayed({
                        if (activeSessionId == speechSessionId && conversationAutoListen &&
                            !hasPendingVoiceChoice()) startListening()
                    }, VoiceTiming.AUTO_RETRY_DELAY_MS)
                    return
                }
                if (awaitingWhatsAppProfileChoice) {
                    // O reconhecimento pode encerrar cedo ou falhar por silêncio/ruído.
                    // Dar várias janelas de escuta sem anunciar falha após apenas duas tentativas.
                    when {
                        whatsappProfileChoiceRetries < 3 -> {
                            whatsappProfileChoiceRetries++
                            updateStatus("Aguardando sua resposta. Perfil 1: Vivo, principal ou primeiro. Perfil 2: Tim, secundário ou segundo.")
                            window.decorView.postDelayed({
                                if (awaitingWhatsAppProfileChoice) startListening()
                            }, 900L)
                        }
                        whatsappProfileChoiceRetries == 3 -> {
                            whatsappProfileChoiceRetries++
                            updateStatus("Ainda aguardando. Vou repetir a pergunta e ouvir novamente.")
                            speakAndListenForProfile("Qual perfil deseja usar? Diga perfil um, Vivo, principal ou primeiro; ou perfil dois, Tim, secundário ou segundo.")
                        }
                        whatsappProfileChoiceRetries < 6 -> {
                            whatsappProfileChoiceRetries++
                            updateStatus("Não captei sua resposta. Tente dizer apenas um ou dois.")
                            window.decorView.postDelayed({
                                if (awaitingWhatsAppProfileChoice) startListening()
                            }, 1200L)
                        }
                        else -> {
                            awaitingWhatsAppProfileChoice = false
                            whatsappProfileChoiceRetries = 0
                            updateStatus("Não consegui ouvir a escolha após várias tentativas. Toque no microfone para tentar novamente.")
                            speak("Não consegui ouvir sua escolha. Toque no microfone quando estiver pronto e diga perfil um ou perfil dois.")
                        }
                    }
                } else if (awaitingWazeDestination || awaitingWazeConfirmation || awaitingCallChoice || awaitingPhoneChoice || awaitingMessageContactChoice || awaitingMessageRecipientRetry || awaitingMessageDictation || awaitingCallConfirmation) {
                    // Não cancela a etapa por silêncio ou falha momentânea do reconhecedor.
                    updateStatus("Continuo aguardando sua resposta. Pode falar novamente.")
                    window.decorView.postDelayed({
                        if (awaitingWazeDestination || awaitingWazeConfirmation || awaitingCallChoice || awaitingPhoneChoice || awaitingMessageContactChoice || awaitingMessageRecipientRetry || awaitingMessageDictation || awaitingCallConfirmation) startListening()
                    }, 650L)
                } else {
                    updateStatus("Não consegui reconhecer a fala. Toque no microfone e tente novamente.")
                }
            }
            override fun onResults(results: Bundle?) {
                if (activeSessionId != speechSessionId) return
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val spoken = when {
                    awaitingWhatsAppProfileChoice ->
                        candidates.firstOrNull { isProfileOne(it) || isProfileTwo(it) } ?: candidates.firstOrNull().orEmpty()
                    awaitingCallChoice ->
                        candidates.firstOrNull { resolveListChoice(it, callChoices.size) != null } ?: candidates.firstOrNull().orEmpty()
                    awaitingPhoneChoice ->
                        candidates.firstOrNull { resolvePhoneChoice(it) != null } ?: candidates.firstOrNull().orEmpty()
                    awaitingMessageContactChoice ->
                        candidates.firstOrNull { resolveListChoice(it, messageContactChoices.size) != null ||
                            messageContactChoices.any { contact -> normalizeVoiceChoice(contact.name) == normalizeVoiceChoice(it) } }
                            ?: candidates.firstOrNull().orEmpty()
                    awaitingMessageDictation ->
                        candidates.firstOrNull {
                            val normalized = normalizeVoiceChoice(it)
                            normalized in setOf("cancelar", "cancela", "desistir", "cancelar mensagem") ||
                                listOf("finalizar mensagem", "concluir mensagem", "terminar mensagem", "encerrar ditado", "finalizar ditado")
                                    .any { phrase -> normalized.endsWith(phrase) }
                        } ?: candidates.firstOrNull().orEmpty()
                    awaitingCallConfirmation || awaitingWazeConfirmation ->
                        candidates.firstOrNull { isYes(it) || isNo(it) } ?: candidates.firstOrNull().orEmpty()
                    else -> candidates.firstOrNull().orEmpty()
                }
                recognitionRetryCount = 0
                conversationAutoListen = false
                commandText.text = "Você disse: $spoken"
                handleCommand(spoken)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (activeSessionId != speechSessionId || !awaitingMessageDictation) return
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (partial.isNotBlank()) updateStatus("Ditando: ${pendingMessageDraft} ${partial}".trim())
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(
                RecognizerIntent.EXTRA_PROMPT,
                when {
                    awaitingWhatsAppProfileChoice -> "Diga perfil um ou perfil dois"
                    awaitingCallChoice -> "Diga apenas o número da opção ou a cor correspondente"
                    awaitingPhoneChoice -> "Diga padrão ou o número da opção"
                    awaitingMessageContactChoice -> "Diga o número da opção ou o nome completo do contato"
                    awaitingCallConfirmation -> "Diga sim ou não"
                    else -> "Fale seu comando para a AURORA IA"
                }
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 10)
            // A escolha de perfil precisa de uma janela maior: respostas curtas como
            // "Vivo", "TIM" e "primeiro" não podem ser cortadas por silêncio precoce.
            val dictating = awaitingMessageDictation
            val choice = awaitingWhatsAppProfileChoice || awaitingWazeConfirmation ||
                awaitingWazeDestination || awaitingCallConfirmation || awaitingCallChoice ||
                awaitingPhoneChoice || awaitingMessageContactChoice || awaitingMessageRecipientRetry
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                when { dictating -> VoiceTiming.DICTATION_MINIMUM_MS; choice -> VoiceTiming.CHOICE_MINIMUM_MS; else -> VoiceTiming.COMMAND_MINIMUM_MS })
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                when { dictating -> VoiceTiming.DICTATION_POSSIBLY_COMPLETE_MS; choice -> VoiceTiming.CHOICE_POSSIBLY_COMPLETE_MS; else -> VoiceTiming.COMMAND_POSSIBLY_COMPLETE_MS })
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                when { dictating -> VoiceTiming.DICTATION_COMPLETE_MS; choice -> VoiceTiming.CHOICE_COMPLETE_MS; else -> VoiceTiming.COMMAND_COMPLETE_MS })
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            updateStatus("Não foi possível iniciar o reconhecimento de fala.")
        }
    }

    private fun normalizeVoiceChoice(raw: String): String =
        java.text.Normalizer.normalize(raw.lowercase(Locale("pt", "BR")), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun resolveListChoice(raw: String, size: Int): Int? {
        val value = normalizeVoiceChoice(raw)
        if (value.isBlank()) return null
        if (value.contains("cancelar") || value.contains("nenhuma")) return -1

        // Aceita a cor isolada ou dentro de frases como "opção azul".
        val colors = listOf(
            setOf("azul", "azuis"),
            setOf("amarelo", "amarela"),
            setOf("verde", "verdes"),
            setOf("vermelho", "vermelha"),
            setOf("roxo", "roxa"),
            setOf("laranja"),
            setOf("rosa"),
            setOf("marrom"),
            setOf("cinza"),
            setOf("preto", "preta")
        )
        colors.forEachIndexed { index, variants ->
            if (index < size && variants.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(value) }) return index
        }

        // Aceita dígitos, números por extenso e ordinais, mesmo acompanhados de
        // "opção", "número", "alternativa" ou "contato".
        val numberVariants = listOf(
            setOf("1", "um", "uma", "primeiro", "primeira", "primeira opcao", "opcao um", "numero um"),
            setOf("2", "dois", "duas", "segundo", "segunda", "segunda opcao", "opcao dois", "numero dois"),
            setOf("3", "tres", "terceiro", "terceira", "terceira opcao", "opcao tres", "numero tres"),
            setOf("4", "quatro", "quarto", "quarta", "quarta opcao", "opcao quatro", "numero quatro"),
            setOf("5", "cinco", "quinto", "quinta"),
            setOf("6", "seis", "sexto", "sexta"),
            setOf("7", "sete", "setimo", "setima"),
            setOf("8", "oito", "oitavo", "oitava"),
            setOf("9", "nove", "nono", "nona"),
            setOf("10", "dez", "decimo", "decima")
        )
        numberVariants.forEachIndexed { index, variants ->
            if (index < size && variants.any { variant ->
                if (variant.contains(" ")) value.contains(variant)
                else Regex("\\b${Regex.escape(variant)}\\b").containsMatchIn(value)
            }) return index
        }

        // Alguns reconhecedores retornam "dois" como "2ª"/"2o" ou frases curtas.
        val compact = value.replace(" ", "")
        val digit = Regex("^(?:opcao|numero|alternativa)?(\\d{1,2})(?:a|o|º|ª)?$").matchEntire(compact)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (digit != null && digit in 1..size) return digit - 1
        return null
    }

    private fun resolvePhoneChoice(raw: String): Int? {
        val value = normalizeVoiceChoice(raw)
        if (value.contains("cancelar")) return -1
        if (value.contains("padrao") || value.contains("principal") || value.contains("preferencial")) {
            return pendingPhoneChoices.indexOfFirst { it.isPrimary }.takeIf { it >= 0 } ?: 0
        }
        val index = resolveListChoice(value, pendingPhoneChoices.size)
        if (index != null) return index
        return pendingPhoneChoices.indexOfFirst { phone ->
            val label = normalizeVoiceChoice(phone.label)
            label.isNotBlank() && (value == label || value.contains(label))
        }.takeIf { it >= 0 }
    }

    private fun isYes(raw: String): Boolean {
        val value = normalizeVoiceChoice(raw)
        return value == "sim" || value.startsWith("sim ") ||
            value in setOf("confirmar", "confirmo", "pode ligar", "ligar", "pode ir",
                "pode seguir", "isso mesmo", "correto", "está certo", "esta certo", "positivo") ||
            value.startsWith("pode seguir ") || value.startsWith("pode ir ")
    }

    private fun isNo(raw: String): Boolean {
        val value = normalizeVoiceChoice(raw)
        return value in setOf("nao", "não", "cancela", "cancelar", "nao ligar",
            "negativo", "deixa", "deixa pra la", "deixa para la") ||
            value.startsWith("não ") || value.startsWith("nao ")
    }

    private fun normalizeProfileChoice(raw: String): String =
        raw.lowercase(Locale("pt", "BR"))
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isProfileOne(raw: String): Boolean {
        val value = normalizeProfileChoice(raw)
        return value.matches(Regex("^(perfil )?(1|um|uma|primeiro|primeira|primeiro perfil|primeira opção|primeira opcao|perfil primeiro|primeiro whatsapp|primeira conta|número um|numero um|opção um|opcao um|opção 1|opcao 1|principal|pessoal)$")) ||
            value.matches(Regex(".*\\b(1|um|uma|primeiro|primeira)\\b.*")) ||
            value.contains("perfil principal") || value.contains("whatsapp pessoal") ||
            value.contains("primeiro whatsapp") || value.contains("primeira opção") || value.contains("primeira opcao") ||
            value == "vivo" || value.contains("linha vivo") || value.contains("whatsapp vivo") || value == "pessoal" || value == "principal" || value == "primario" || value == "primeiro" || value == "primeira" || value == "linha principal" || value == "linha um" || value == "linha 1" || value.contains("perfil pessoal") || value.contains("perfil principal") || value.contains("perfil primeiro") || value.contains("whatsapp principal") || value.contains("whatsapp pessoal")
    }

    private fun isProfileTwo(raw: String): Boolean {
        val value = normalizeProfileChoice(raw)
        return value.matches(Regex("^(perfil )?(2|dois|duas|segundo|segunda|segundo perfil|segunda opção|segunda opcao|perfil segundo|segundo whatsapp|segunda conta|número dois|numero dois|opção dois|opcao dois|opção 2|opcao 2)$")) ||
            value.matches(Regex(".*\\b(2|dois|duas|segundo|segunda)\\b.*")) ||
            value.contains("segundo whatsapp") || value.contains("segunda opção") || value.contains("segunda opcao") ||
            value == "tim" || value.contains("linha tim") || value.contains("whatsapp tim") || value == "secundario" || value == "secundaria" || value == "segundo" || value == "segunda" || value == "linha secundaria" || value == "linha dois" || value == "linha 2" || value == "profissional" ||
            value == "trabalho" || value.contains("perfil profissional") || value.contains("whatsapp profissional") ||
            value.contains("whatsapp comercial") || value.contains("whatsapp trabalho") || value.contains("perfil secundario") || value.contains("perfil segundo") || value.contains("whatsapp secundario")
    }

    // Bloqueio explícito de comandos para abrir ou acessar aplicativos financeiros.
    // A AURORA não possui e não deverá receber uma função genérica de abertura de apps.
    private fun isBankingAppRequest(command: String): Boolean {
        val value = normalizeVoiceChoice(command)
        val action = listOf("abrir", "abra", "abre", "acessar", "acesse", "entrar", "entre",
            "iniciar", "inicie", "executar", "rodar", "ir para", "meu banco", "aplicativo",
            "app", "banco", "carteira", "pix").any { value.contains(it) }
        if (!action) return false

        val financialTargets = listOf(
            "banco do brasil", "caixa", "bradesco", "itau", "santander", "nubank",
            "nu pagamentos", "banco inter", "inter", "c6 bank", "picpay", "mercado pago",
            "mercado livre", "pagbank", "pagseguro", "iti", "neon", "next", "btg",
            "xp investimentos", "sicredi", "sicoob", "safra", "banco pan", "banrisul",
            "banestes", "banese", "banco bv", "bv financeira", "daycoval", "will bank",
            "original", "stone", "infinitepay", "recargapay", "99pay"
        )
        val explicitBankTerms = listOf("aplicativo bancario", "app bancario", "app do banco",
            "aplicativo do banco", "internet banking", "conta bancaria", "carteira digital",
            "abrir pix", "fazer pix", "acessar pix")
        return value.contains("banco") || explicitBankTerms.any { value.contains(it) } ||
            financialTargets.any { value.contains(it) }
    }

    private fun handleCommand(raw: String) {
    if (keyguardManager.isKeyguardLocked) {
        updateStatus("Ação bloqueada porque o aparelho está bloqueado.")
        return
    }

    val command = raw.trim()
    val lower = command.lowercase(Locale("pt", "BR"))

    if (awaitingWazeDestination) {
        val destination = raw.trim()
        awaitingWazeDestination = false
        if (normalizeVoiceChoice(destination) in setOf("cancelar", "cancela", "desistir")) {
            pendingWazeDestination = null
            updateStatus("Solicitação de rota cancelada. O Waze não foi aberto.")
            speak("Rota cancelada.")
        } else if (destination.isBlank()) {
            updateStatus("Não reconheci o destino. Diga o local novamente.")
            requestWazeDestination()
        } else {
            pendingWazeDestination = destination
            awaitingWazeConfirmation = true
            updateStatus("Destino reconhecido: $destination. Confirme dizendo sim ou não.")
            speakAndListenForProfile("Você deseja ir para $destination? Diga sim para confirmar ou não para cancelar.")
        }
        return
    }

    if (awaitingWazeConfirmation) {
        awaitingWazeConfirmation = false
        val destination = pendingWazeDestination
        pendingWazeDestination = null
        if (isYes(raw) && !destination.isNullOrBlank()) {
            openWazeDestination(destination)
        } else {
            updateStatus("Rota cancelada. O Waze não foi aberto.")
            speak("Tudo bem. Cancelei a rota.")
        }
        return
    }

    if (awaitingMessageRecipientRetry) {
        if (normalizeVoiceChoice(raw) in setOf("cancelar", "cancela", "desistir")) {
            awaitingMessageRecipientRetry = false
            pendingMessageRecipientName = null
            pendingMessageWhatsAppPackage = null
            updateStatus("Busca cancelada. Nenhuma mensagem foi preparada.")
            speak("Busca cancelada.")
        } else {
            val packageName = pendingMessageWhatsAppPackage ?: "com.whatsapp"
            awaitingMessageRecipientRetry = false
            beginWhatsAppMessage(raw.trim(), packageName)
        }
        return
    }

    if (awaitingMessageContactChoice) {
        val value = normalizeVoiceChoice(raw)
        val listChoice = resolveListChoice(raw, messageContactChoices.size)
        val selectedByName = if (listChoice == null) messageContactChoices.indexOfFirst {
            val candidate = normalizeVoiceChoice(it.name)
            candidate == value || (value.length >= 5 && candidate == value)
        } else -1
        val selectedIndex = if (listChoice != null) listChoice else selectedByName
        when {
            selectedIndex == -1 -> {
                awaitingMessageContactChoice = false
                messageContactChoices = emptyList()
                pendingMessageRecipientName = null
                pendingMessageWhatsAppPackage = null
                updateStatus("Escolha do destinatário cancelada. Nenhuma mensagem foi preparada.")
                speak("Escolha cancelada.")
            }
            selectedIndex != null && selectedIndex in messageContactChoices.indices -> {
                val contact = messageContactChoices[selectedIndex]
                awaitingMessageContactChoice = false
                messageContactChoices = emptyList()
                prepareMessageForContact(contact)
            }
            else -> {
                updateStatus("Não identifiquei o destinatário. Diga o número da opção ou o nome completo como aparece na lista.")
                speakAndListenForProfile("Não identifiquei. Diga o número da opção ou o nome completo do contato.")
            }
        }
        return
    }

    if (awaitingMessageDictation) {
        val spoken = raw.trim()
        val normalized = normalizeVoiceChoice(spoken)
        if (normalized in setOf("cancelar", "cancela", "desistir", "cancelar mensagem")) {
            awaitingMessageDictation = false
            finishMessageButton.visibility = android.view.View.GONE
            pendingMessageDraft.clear()
            pendingMessageRecipientName = null
            pendingMessageRecipientNumber = null
            pendingMessageWhatsAppPackage = null
            pendingMessageProfileIndex = null
            updateStatus("Preparação da mensagem cancelada.")
            speak("Mensagem cancelada.")
            return
        }
        val finishPhrases = listOf("finalizar mensagem", "concluir mensagem", "terminar mensagem", "encerrar ditado", "finalizar ditado")
        val finishPhrase = finishPhrases.firstOrNull { normalized.endsWith(it) }
        val segment = if (finishPhrase != null) spoken.dropLast(finishPhrase.length).trim() else spoken
        if (segment.isNotBlank()) {
            val accumulated = pendingMessageDraft.toString().trim()
            val normalizedSegment = normalizeVoiceChoice(segment)
            val normalizedAccumulated = normalizeVoiceChoice(accumulated)
            val isRepeatedTail = normalizedSegment.isNotBlank() &&
                (normalizedAccumulated == normalizedSegment ||
                 normalizedAccumulated.endsWith(" $normalizedSegment"))
            if (!isRepeatedTail) {
                if (pendingMessageDraft.isNotEmpty()) pendingMessageDraft.append(" ")
                pendingMessageDraft.append(segment)
            }
        }
            if (finishPhrase != null) {
                finishMessageDictation()
            } else {
            updateStatus("Texto acumulado: ${pendingMessageDraft}. Continue ditando. Para revisar, diga ‘finalizar mensagem’. Para apagar, diga ‘cancelar’. ")
            // Cada pausa encerra apenas um trecho de reconhecimento; o texto acumulado
            // permanece e uma nova janela de ditado é iniciada automaticamente.
            window.decorView.postDelayed({ if (awaitingMessageDictation) startListening() }, 300L)
        }
        return
    }

    if (awaitingWhatsAppProfileChoice) {
        val choice = normalizeProfileChoice(lower)
        when {
            isProfileOne(choice) -> {
                awaitingWhatsAppProfileChoice = false
                whatsappProfileChoiceRetries = 0
                val pendingRecipient = pendingMessageRecipientName
                if (!pendingRecipient.isNullOrBlank()) {
                    val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
                    val packageName = prefs.getString("profile_1_package", null)
                        ?.takeIf { it == "com.whatsapp" || it == "com.whatsapp.w4b" }
                        ?: prefs.getString("whatsapp_package", "com.whatsapp") ?: "com.whatsapp"
                    pendingMessageWhatsAppPackage = packageName
                    pendingMessageProfileIndex = 0
                    updateStatus("Perfil 1 selecionado para $pendingRecipient.")
                    beginWhatsAppMessage(pendingRecipient, packageName)
                } else {
                    updateStatus("Ok, perfil 1.")
                    speak("Ok, perfil um.")
                    openWhatsApp()
                }
            }
            isProfileTwo(choice) -> {
                awaitingWhatsAppProfileChoice = false
                whatsappProfileChoiceRetries = 0
                val pendingRecipient = pendingMessageRecipientName
                if (!pendingRecipient.isNullOrBlank()) {
                    val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
                    if (!prefs.getBoolean("profile_2_enabled", false)) {
                        updateStatus("O perfil 2 está desativado. Ative-o nas configurações.")
                        speak("O perfil dois está desativado.")
                        return
                    }
                    val packageName = prefs.getString("profile_2_package", "com.whatsapp") ?: "com.whatsapp"
                    pendingMessageWhatsAppPackage = packageName
                    pendingMessageProfileIndex = 1
                    updateStatus("Perfil 2 selecionado para $pendingRecipient.")
                    beginWhatsAppMessage(pendingRecipient, packageName)
                } else {
                    updateStatus("Ok, perfil 2.")
                    speak("Ok, perfil dois.")
                    openWhatsAppProfile2()
                }
            }
            else -> {
                // Não encerrar a seleção após uma transcrição ambígua: a opção 1
                // costuma ser transcrita de forma variável pelo reconhecedor.
                whatsappProfileChoiceRetries++
                updateStatus("Não identifiquei a opção. Para o perfil 1, diga Vivo, principal ou primeiro. Para o perfil 2, diga Tim, secundário ou segundo.")
                if (whatsappProfileChoiceRetries >= 3) {
                    whatsappProfileChoiceRetries = 0
                    speakAndListenForProfile("Diga Vivo, principal ou primeiro para o perfil 1; Tim, secundário ou segundo para o perfil 2.")
                } else {
                    speakAndListenForProfile("Não entendi. Diga Vivo, principal ou primeiro; ou Tim, secundário ou segundo.")
                }
            }
        }
        return
    }

    if (awaitingCallChoice) {
        val choice = resolveListChoice(raw, callChoices.size) ?: -99
        when {
            choice == -1 -> {
                awaitingCallChoice = false
                callChoices = emptyList()
                updateStatus("Seleção cancelada.")
                speak("Seleção cancelada.")
            }
            choice in callChoices.indices -> {
                awaitingCallChoice = false
                offerPhoneChoices(callChoices[choice])
            }
            else -> speakAndListenForProfile("Não identifiquei o contato. Diga o número da opção ou o nome completo.")
        }
        return
    }

    if (awaitingPhoneChoice) {
        val selectedIndex = resolvePhoneChoice(raw) ?: -99
        when {
            selectedIndex == -1 -> {
                awaitingPhoneChoice = false
                pendingPhoneChoices = emptyList()
                updateStatus("Escolha do telefone cancelada.")
                speak("Escolha do telefone cancelada.")
            }
            selectedIndex in pendingPhoneChoices.indices -> {
                val selected = pendingPhoneChoices[selectedIndex]
                awaitingPhoneChoice = false
                pendingPhoneChoices = emptyList()
                pendingCallNumber = selected.number
                awaitingCallConfirmation = true
                val contact = pendingCallName ?: "contato"
                updateStatus("Telefone selecionado para $contact: ${selected.label}. Deseja ligar? Responda sim ou não.")
                speakAndListenForProfile("Você escolheu o telefone ${selected.label} de $contact. Deseja ligar? Diga sim ou não.")
            }
            else -> speakAndListenForProfile("Não identifiquei o telefone. Diga padrão, primeiro, segundo ou o tipo do número.")
        }
        return
    }

    if (awaitingCallConfirmation) {
        awaitingCallConfirmation = false
        if (isYes(raw)) {
            val number = pendingCallNumber
            val name = pendingCallName ?: "contato"
            if (number.isNullOrBlank()) { updateStatus("Não há número pendente."); return }
            try {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                updateStatus("Discador aberto para $name. Confira o número e confirme a chamada manualmente.")
                speak("Abri o discador para $name. Confirme a chamada no aparelho.")
            } catch (_: Exception) {
                updateStatus("Não foi possível abrir o discador. Nenhuma chamada foi realizada.")
            }
            pendingCallNumber = null
            pendingCallName = null
        } else {
            pendingCallNumber = null
            pendingCallName = null
            updateStatus("Ligação cancelada.")
            speak("Ligação cancelada.")
        }
        return
    }

    val settings = getSharedPreferences("aurora_settings", MODE_PRIVATE)
    // Só reconhece intenção explícita de navegação. Menções ou perguntas sobre
    // Waze/rotas permanecem na conversa e nunca abrem aplicativos.
    val asksWaze = lower in setOf("waze", "abrir waze", "abrir o waze", "abra waze", "abra o waze", "iniciar waze") ||
        lower.startsWith("abrir waze e ") || lower.startsWith("abrir o waze e ") ||
        lower.startsWith("abra waze e ") || lower.startsWith("abra o waze e ") ||
        lower.startsWith("navegar para ") || lower.startsWith("navegar até ") ||
        lower.startsWith("navegue para ") || lower.startsWith("navegue até ") ||
        lower.startsWith("rota para ") || lower.startsWith("rota até ") ||
        lower.startsWith("ir para ") || lower.startsWith("ir até ")
    val asksWhatsApp = lower.contains("whatsapp") || lower == "vivo" || lower == "tim" ||
        lower == "pessoal" || lower == "profissional" || lower == "trabalho" ||
        lower == "primeiro" || lower == "segundo" || lower.contains("perfil 1") || lower.contains("perfil 2")
    val messageVerbs = listOf("enviar mensagem", "envie mensagem", "manda mensagem", "mandar mensagem", "mande mensagem", "enviar um whatsapp", "mandar um whatsapp", "escrever para", "falar com")
    val asksMessage = lower.startsWith("preparar mensagem:") ||
        lower.startsWith("corrigir mensagem:") ||
        (lower.contains("mensagem") && lower.contains("para ") &&
            (messageVerbs.any { lower.contains(it) } || lower.contains("whatsapp") || lower.startsWith("mensagem para "))) ||
        (lower.contains("whatsapp") && lower.contains("para ") &&
            listOf("enviar", "envie", "manda", "mandar", "mande", "escreva", "preparar").any { lower.contains(it) })
    val asksDialer = lower.startsWith("ligar para ") || lower.startsWith("ligue para ")

    if (asksWaze && !settings.getBoolean("waze_enabled", true)) {
        updateStatus("A integração com o Waze está desativada nas configurações.")
        speak("A integração com o Waze está desativada.")
        return
    }
    if (asksWhatsApp && !settings.getBoolean("whatsapp_commands_enabled", true)) {
        updateStatus("Os comandos do WhatsApp estão desativados nas configurações.")
        speak("Os comandos do WhatsApp estão desativados.")
        return
    }
    if (asksMessage && !settings.getBoolean("message_review_enabled", true)) {
        updateStatus("A preparação de mensagens está desativada nas configurações.")
        speak("A preparação de mensagens está desativada.")
        return
    }
    if (asksDialer && !settings.getBoolean("dialer_enabled", true)) {
        updateStatus("A abertura do discador está desativada nas configurações.")
        speak("A abertura do discador está desativada.")
        return
    }

    when {
        isBankingAppRequest(lower) -> {
            updateStatus("Bloqueado por segurança: a AURORA IA não abre aplicativos bancários.")
            speak("Por segurança, não posso abrir aplicativos bancários.")
        }

    lower == "abrir waze" ||
    lower == "abrir o waze" ||
    lower == "abra o waze" ||
    lower == "abra waze" ||
    lower == "waze" -> {
        requestWazeDestination()
    }
    asksWaze ||
        lower.contains("rota para casa") ||
        lower.contains("ir para casa") ||
        lower.contains("navegar para") ||
        lower.contains("navegar até") ||
        lower.contains("rota para") ||
        lower.contains("rota até") -> {

            val destination = extractWazeDestination(command)

            if (destination.isBlank() ||
                destination.equals("waze", ignoreCase = true)) {
                requestWazeDestination()
            } else {
                pendingWazeDestination = destination
                awaitingWazeConfirmation = true
                updateStatus("Destino reconhecido: $destination. Confirme dizendo sim ou não.")
                speakAndListenForProfile("Você deseja ir para $destination? Diga sim para confirmar ou não para cancelar.")
            }
        }

        asksMessage && !lower.startsWith("preparar mensagem:") && !lower.startsWith("corrigir mensagem:") -> {
            var recipient = command.substringAfter("para", "").trim()
            recipient = recipient
                .replace(Regex("(?i)\\s+(no|na|pelo|pela)\\s+perfil\\s+(1|um|primeiro|2|dois|segundo)\\s*$"), "")
                .replace(Regex("(?i)\\s+(perfil\\s*)?(1|um|primeiro|2|dois|segundo)\\s*$"), "")
                .replace(Regex("(?i)\\s+(por favor|agora|no whatsapp|pelo whatsapp)$"), "")
                .trim(' ', '.', ',', '!', '?')
            val requestedProfile2 = isProfileTwo(lower)
            val requestedProfile1 = isProfileOne(lower)
            val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
            val profileIndex = when {
                requestedProfile2 -> 1
                requestedProfile1 -> 0
                prefs.getBoolean("profile_1_enabled", true) && prefs.getBoolean("profile_2_enabled", false) -> -1
                prefs.getBoolean("profile_2_enabled", false) && !prefs.getBoolean("profile_1_enabled", true) -> 1
                else -> 0
            }
            if (recipient.isBlank()) {
                updateStatus("Diga o nome do contato para a mensagem.")
                speak("Para quem você deseja enviar a mensagem?")
                return
            }
            if (profileIndex == -1) {
                pendingMessageRecipientName = recipient
                awaitingWhatsAppProfileChoice = true
                whatsappProfileChoiceRetries = 0
                updateStatus("Destinatário: $recipient. Escolha o perfil 1 ou perfil 2.")
                speakAndListenForProfile("Para enviar a mensagem a $recipient, diga perfil um ou perfil dois.")
                return
            }
            if (profileIndex == 1 && !prefs.getBoolean("profile_2_enabled", false)) {
                updateStatus("O perfil 2 está desativado. Ative-o nas configurações.")
                speak("O perfil dois está desativado.")
                return
            }
            if (profileIndex == 0 && !prefs.getBoolean("profile_1_enabled", true)) {
                updateStatus("O perfil 1 está desativado. Ative-o nas configurações.")
                speak("O perfil um está desativado.")
                return
            }
            val packageName = prefs.getString("profile_${profileIndex + 1}_package", null)
                ?.takeIf { it == "com.whatsapp" || it == "com.whatsapp.w4b" }
                ?: if (profileIndex == 0) prefs.getString("whatsapp_package", "com.whatsapp") ?: "com.whatsapp" else "com.whatsapp"
            pendingMessageProfileIndex = profileIndex
            pendingMessageWhatsAppPackage = packageName
            beginWhatsAppMessage(recipient, packageName)
        }

        (lower.contains("whatsapp") && (lower.contains("tim") || lower.contains("perfil 2") || lower.contains("perfil dois"))) ||
        lower.contains("whatsapp 2") ||
        lower.contains("whatsapp dois") ||
        lower.contains("segundo whatsapp") ||
        lower.contains("whatsapp secundário") ||
        lower.contains("whatsapp secundario") ||
        lower.contains("whatsapp profissional") ||
        lower.contains("whatsapp comercial") ||
        (lower.contains("whatsapp") && lower.contains("trabalho")) -> {
            openWhatsAppProfile2()
        }

        (lower.contains("whatsapp") && (lower.contains("vivo") || lower.contains("perfil 1") || lower.contains("perfil um"))) ||
        lower.contains("whatsapp pessoal") ||
        lower.contains("whatsapp principal") ||
        lower.contains("whatsapp 1") ||
        lower.contains("whatsapp um") -> {
            openWhatsApp()
        }

        lower.contains("abrir whatsapp") || lower == "whatsapp" || lower.contains("qual whatsapp") || lower.contains("qual perfil do whatsapp") || lower.contains("qual whatsapp abrir") -> {
            val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
            val profile1Enabled = prefs.getBoolean("profile_1_enabled", true)
            val profile2Enabled = prefs.getBoolean("profile_2_enabled", false)
            if (profile1Enabled && profile2Enabled) {
                awaitingWhatsAppProfileChoice = true
                whatsappProfileChoiceRetries = 0
                updateStatus("Aguardando escolha: perfil 1 (Vivo, principal, primeiro) ou perfil 2 (Tim, secundário, segundo).")
                speakAndListenForProfile("Qual WhatsApp deseja abrir? Diga perfil um, Vivo, principal ou primeiro; ou perfil dois, Tim, secundário ou segundo.")
            } else if (profile2Enabled && !profile1Enabled) {
                openWhatsAppProfile2()
            } else {
                openWhatsApp()
            }
        }

        lower.startsWith("preparar mensagem:") ||
        lower.startsWith("corrigir mensagem:") -> {
            val message = command.substringAfter(":").trim()

            if (message.isBlank()) {
                updateStatus("Diga preparar mensagem e depois fale o texto.")
            } else {
                showMessageReview(message)
            }
        }

        lower.startsWith("ligar para ") ||
        lower.startsWith("ligue para ") -> {
            val contactName = command.substringAfter("para", "").trim()

            if (contactName.isBlank()) {
                updateStatus("Diga o nome do contato, por exemplo: ligar para João.")
                speak("Qual contato você deseja localizar?")
            } else {
                openContactDialer(contactName)
            }
        }

        else -> {
            askQwenForGeneralResponse(command)
        }
    }
}

private fun extractWazeDestination(command: String): String {
    var destination = command.trim()

    val prefixes = listOf(
        "aurora ia",
        "aurora",
        "por favor",
        "você pode",
        "pode",
        "abra o",
        "abra",
        "abrir o",
        "abrir",
        "waze"
    )

    for (prefix in prefixes) {
        destination = destination.replaceFirst(
            Regex("^${Regex.escape(prefix)}\\b", RegexOption.IGNORE_CASE),
            ""
        ).trim()
    }

    val markers = listOf(
        "e me leve para",
        "e me leve até",
        "e trace uma rota para",
        "e trace uma rota até",
        "e coloque um endereço de",
        "e procure o endereço de",
        "e procure",
        "e pesquise",
        "e coloque",
        "navegar para",
        "navegar até",
        "ir para",
        "ir até",
        "rota para",
        "rota até",
        "endereço de",
        "endereço",
        "destino",
        "até",
        "para"
    )

    for (marker in markers) {
        val index = destination.indexOf(marker, ignoreCase = true)
        if (index >= 0) {
            destination = destination.substring(index + marker.length).trim()
            break
        }
    }

    destination = destination
        .replace(Regex("^[\\s,:-]+"), "")
        .replace(Regex("[.!?,]+$"), "")
        .trim()

    return destination
}

private fun openWazeDestination(destination: String) {
    val encodedDestination = Uri.encode(destination)
    val uri = Uri.parse(
        "https://waze.com/ul?q=$encodedDestination&navigate=no"
    )

    try {
        startActivity(Intent(Intent.ACTION_VIEW, uri))
        updateStatus(
            "Solicitei ao Waze a busca por: $destination. Confira o destino antes de iniciar a navegação."
        )
    } catch (_: Exception) {
        updateStatus("Não consegui abrir o Waze. Verifique se ele está instalado.")
    }
}
   private fun openWaze() {
    try {
        val launchIntent =
            packageManager.getLaunchIntentForPackage("com.waze")

        if (launchIntent != null) {
            startActivity(launchIntent)
            updateStatus("Waze aberto. Diga o destino quando quiser preparar uma rota.")
            speak("Waze aberto. Para onde você quer ir?")
        } else {
            val intent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://waze.com/")
            )
            startActivity(intent)
            updateStatus("Abrindo a página do Waze.")
        }
    } catch (_: Exception) {
        updateStatus("Não consegui abrir o Waze. Verifique se ele está instalado.")
        speak("Não consegui abrir o Waze.")
    }
}
    private fun selectWhatsApp() {
        if (keyguardManager.isKeyguardLocked) {
            updateStatus("Ação bloqueada: desbloqueie o aparelho antes de alterar as configurações.")
            return
        }

        val options = arrayOf("WhatsApp comum", "WhatsApp Business")
        val packages = arrayOf("com.whatsapp", "com.whatsapp.w4b")
        val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
        val currentPackage = prefs.getString("whatsapp_package", "com.whatsapp")
        val checkedItem = packages.indexOf(currentPackage).takeIf { it >= 0 } ?: 0

        AlertDialog.Builder(this)
            .setTitle("Escolha o WhatsApp preferido")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                val selectedPackage = packages[which]
                prefs.edit().putString("whatsapp_package", selectedPackage).apply()
                val selectedName = options[which]
                updateStatus("Preferência salva: $selectedName.")
                Toast.makeText(this, "$selectedName será usado no comando 'abrir WhatsApp'.", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun hasPendingVoiceChoice(): Boolean =
        awaitingWazeDestination || awaitingWazeConfirmation || awaitingWhatsAppProfileChoice || awaitingCallConfirmation || awaitingCallChoice || awaitingPhoneChoice || awaitingMessageContactChoice || awaitingMessageRecipientRetry || awaitingMessageDictation

    private fun requestWazeDestination() {
        pendingWazeDestination = null
        awaitingWazeConfirmation = false
        awaitingWazeDestination = true
        updateStatus("Aguardando o destino. Diga o endereço ou nome do local; diga cancelar para desistir.")
        speakAndListenForProfile("Para onde você deseja ir? Diga o destino. Ainda não vou abrir o Waze.")
    }

    private fun speakAndListenForProfile(message: String) {
        // Invalida a escuta anterior e qualquer callback de áudio de uma pergunta antiga.
        speechSessionId++
        val utteranceToken = ++ttsGeneration
        val utteranceId = "aurora-prompt-$utteranceToken"
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        val engine = tts
        if (engine == null) {
            updateStatus("Preparando a voz da AURORA…")
            window.decorView.postDelayed({
                if (utteranceToken == ttsGeneration && hasPendingVoiceChoice()) startListening()
            }, 700L)
            return
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onError(utteranceId: String?) {
                runOnUiThread {
                    if (utteranceId == this@speakAndListenForProfile.let { "aurora-prompt-$utteranceToken" } &&
                        utteranceToken == ttsGeneration && hasPendingVoiceChoice()) {
                        window.decorView.postDelayed({
                            if (utteranceToken == ttsGeneration && hasPendingVoiceChoice()) startListening()
                        }, VoiceTiming.AFTER_TTS_DELAY_MS)
                    }
                }
            }
            override fun onDone(utteranceId: String?) {
                runOnUiThread {
                    if (utteranceId == "aurora-prompt-$utteranceToken" &&
                        utteranceToken == ttsGeneration && hasPendingVoiceChoice()) {
                        window.decorView.postDelayed({
                            if (utteranceToken == ttsGeneration && hasPendingVoiceChoice()) startListening()
                        }, VoiceTiming.AFTER_TTS_DELAY_MS)
                    }
                }
            }
        })
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun openWhatsAppProfile2() {
        val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("profile_2_enabled", false)) {
            updateStatus("O perfil 2 está desativado. Ative-o nas configurações e salve.")
            speak("O perfil dois está desativado. Ative-o nas configurações.")
            return
        }

        val savedComponent = prefs.getString("profile_2_component", null)
        val savedUser = prefs.getString("profile_2_user_handle", null)
        if (savedComponent.isNullOrBlank() || savedUser.isNullOrBlank()) {
            updateStatus("WhatsApp 2 ainda não foi vinculado. Abra as configurações e localize o Dual Messenger.")
            speak("O WhatsApp dois ainda não foi vinculado. Verifique as configurações.")
            return
        }

        val component = android.content.ComponentName.unflattenFromString(savedComponent)
        if (component == null) {
            updateStatus("A seleção do WhatsApp 2 está inválida. Localize-o novamente nas configurações.")
            return
        }

        try {
            val launcherApps = getSystemService(LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
            val targetUser = launcherApps.profiles.firstOrNull { it.toString() == savedUser }
            if (targetUser == null) {
                updateStatus("O perfil do WhatsApp 2 não está acessível. Localize-o novamente nas configurações.")
                speak("Não consegui acessar o perfil dois. Localize-o novamente nas configurações.")
                return
            }
            launcherApps.startMainActivity(component, targetUser, null, null)
            updateStatus("Comando de voz: abrindo a instalação selecionada do WhatsApp 2.")
        } catch (_: SecurityException) {
            updateStatus("O Android/Samsung bloqueou a abertura por voz do WhatsApp 2. Use TESTAR PERFIL 2 nas configurações.")
            speak("O Android bloqueou a abertura do WhatsApp dois por voz.")
        } catch (_: Exception) {
            updateStatus("Não foi possível abrir o WhatsApp 2 por voz. Localize-o novamente nas configurações.")
        }
    }

    private fun openWhatsApp() {
        val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
        val selectedPackage = prefs.getString("whatsapp_package", null)
        val packageToOpen = selectedPackage ?: run {
            val regularAvailable = packageManager.getLaunchIntentForPackage("com.whatsapp") != null
            if (regularAvailable) "com.whatsapp" else "com.whatsapp.w4b"
        }

        val launch = packageManager.getLaunchIntentForPackage(packageToOpen)
        if (launch == null) {
            val selectedName = if (packageToOpen == "com.whatsapp.w4b") "WhatsApp Business" else "WhatsApp comum"
            updateStatus("$selectedName não foi encontrado. Toque em 'ESCOLHER WHATSAPP' e selecione um aplicativo instalado.")
            speak("O WhatsApp selecionado não foi encontrado. Verifique as configurações.")
            return
        }
        try {
            startActivity(launch)
            val selectedName = if (packageToOpen == "com.whatsapp.w4b") "WhatsApp Business" else "WhatsApp comum"
            updateStatus("$selectedName aberto. Nenhuma mensagem foi enviada.")
        } catch (_: Exception) {
            updateStatus("Não consegui abrir o WhatsApp selecionado.")
        }
    }

    private fun openContactDialer(contactName: String) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingDialContactName = contactName
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1002)
            updateStatus("Preciso de permissão para procurar esse contato na sua agenda.")
            return
        }

        try {
            // Pesquisa todos os contatos pelo trecho do nome, sem limitar a quantidade.
            val projection = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME,
                ContactsContract.Contacts.HAS_PHONE_NUMBER
            )
            val selection = "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("%${contactName.trim()}%")
            val found = linkedMapOf<String, ContactChoice>()

            contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                selection,
                args,
                ContactsContract.Contacts.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                val nameIndex = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
                val hasPhoneIndex = cursor.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)

                while (cursor.moveToNext()) {
                    val contactId = cursor.getString(idIndex).orEmpty()
                    val name = cursor.getString(nameIndex).orEmpty().trim()
                    if (contactId.isBlank() || name.isBlank() || cursor.getInt(hasPhoneIndex) <= 0) continue

                    val phones = mutableListOf<ContactPhone>()
                    contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.NUMBER,
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.LABEL,
                            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
                        ),
                        "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                        arrayOf(contactId),
                        ContactsContract.CommonDataKinds.Phone.IS_PRIMARY + " DESC, " +
                            ContactsContract.CommonDataKinds.Phone._ID + " ASC"
                    )?.use { phoneCursor ->
                        while (phoneCursor.moveToNext()) {
                            val number = phoneCursor.getString(0).orEmpty().trim()
                            if (number.isBlank()) continue
                            val type = phoneCursor.getInt(1)
                            val customLabel = phoneCursor.getString(2)
                            val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                                resources, type, customLabel
                            ).toString().ifBlank { "Telefone" }
                            val isPrimary = phoneCursor.getInt(3) != 0
                            if (phones.none { it.number == number }) {
                                phones.add(ContactPhone(number, label, isPrimary))
                            }
                        }
                    }

                    if (phones.isNotEmpty()) {
                        val key = name.lowercase(Locale("pt", "BR")).replace(Regex("\\s+"), " ").trim()
                        if (!found.containsKey(key)) found[key] = ContactChoice(name, phones)
                    }
                }
            }

            val matches = found.values.toList()
            when (matches.size) {
                0 -> {
                    updateStatus("Não encontrei contatos com telefone cujo nome contenha '$contactName'.")
                    speak("Não encontrei contatos com esse nome.")
                }
                1 -> offerPhoneChoices(matches.first())
                else -> {
                    callChoices = matches
                    awaitingCallChoice = true
                    val colors = listOf("azul", "amarelo", "verde", "vermelho", "roxo", "laranja", "rosa", "marrom", "cinza", "preto")
                    val visibleChoices = callChoices.mapIndexed { index, item ->
                        val color = colors.getOrNull(index)
                        if (color != null) "${index + 1}) ${item.name} ($color)"
                        else "${index + 1}) ${item.name}"
                    }.joinToString("\n")
                    updateStatus(
                        "ENCONTREI ${callChoices.size} CONTATOS COM '$contactName'. " +
                            "Confira a lista e escolha pelo número ou nome completo:\n" + visibleChoices
                    )
                    speakAndListenForProfile(
                        "Encontrei ${callChoices.size} contatos com $contactName. " +
                            "A lista completa está na tela. Escolha dizendo o número ou o nome completo."
                    )
                }
            }
        } catch (_: SecurityException) {
            updateStatus("O Android não autorizou a leitura dos contatos. Verifique a permissão nas configurações.")
        } catch (_: ActivityNotFoundException) {
            updateStatus("Não encontrei um aplicativo de telefone disponível.")
        } catch (_: Exception) {
            updateStatus("Não consegui consultar a agenda. Tente novamente.")
        }
    }

    private fun offerPhoneChoices(contact: ContactChoice) {
        pendingCallName = contact.name
        val phones = contact.phones
        if (phones.size == 1) {
            pendingCallNumber = phones.first().number
            awaitingCallConfirmation = true
            updateStatus("Encontrei ${contact.name}. Deseja ligar? Responda sim ou não.")
            speakAndListenForProfile("Encontrei ${contact.name}. Deseja ligar? Diga sim ou não.")
            return
        }

        pendingPhoneChoices = phones
        awaitingPhoneChoice = true
        val defaultIndex = phones.indexOfFirst { it.isPrimary }.takeIf { it >= 0 } ?: 0
        val lines = phones.mapIndexed { index, phone ->
            val defaultText = if (index == defaultIndex) " — padrão" else ""
            "${index + 1}) ${phone.label}$defaultText"
        }.joinToString("\n")
        updateStatus(
            "${contact.name} possui ${phones.size} números. Escolha qual deseja usar; os números não serão exibidos:\n$lines"
        )
        speakAndListenForProfile(
            "${contact.name} possui ${phones.size} telefones. " +
                "Diga padrão para o número principal, ou escolha pelo número da opção ou tipo do telefone."
        )
    }


    private fun beginWhatsAppMessage(recipient: String, packageName: String) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingMessageRecipientName = recipient
            pendingMessageWhatsAppPackage = packageName
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1004)
            updateStatus("Preciso de acesso aos contatos para localizar $recipient.")
            speak("Preciso de permissão para consultar seus contatos.")
            return
        }
        try {
            val projection = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME,
                ContactsContract.Contacts.HAS_PHONE_NUMBER
            )
            val found = linkedMapOf<String, ContactChoice>()
            // Consulta a agenda sem depender de LIKE textual, que pode falhar
            // com acentos, ordem de sobrenomes e nomes compostos.
            contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI, projection,
                null, null,
                ContactsContract.Contacts.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { cursor ->
                val requested = normalizeVoiceChoice(recipient)
                val requestedTokens = requested.split(" ").filter { it.length >= 2 }.toSet()
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0).orEmpty()
                    val name = cursor.getString(1).orEmpty().trim()
                    if (id.isBlank() || name.isBlank() || cursor.getInt(2) <= 0) continue
                    val normalizedName = normalizeVoiceChoice(name)
                    val nameTokens = normalizedName.split(" ").filter { it.length >= 2 }.toSet()
                    val exact = normalizedName == requested
                    val contains = normalizedName.contains(requested) || requested.contains(normalizedName)
                    val tokenMatch = requestedTokens.isNotEmpty() && requestedTokens.all { it in nameTokens }
                    if (!exact && !contains && !tokenMatch) continue
                    val phones = mutableListOf<ContactPhone>()
                    contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.NUMBER,
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.LABEL,
                            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
                        ),
                        "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                        arrayOf(id),
                        ContactsContract.CommonDataKinds.Phone.IS_PRIMARY + " DESC, " +
                            ContactsContract.CommonDataKinds.Phone._ID + " ASC"
                    )?.use { phoneCursor ->
                        while (phoneCursor.moveToNext()) {
                            val number = phoneCursor.getString(0).orEmpty().trim()
                            if (number.isBlank() || phones.any { it.number == number }) continue
                            val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                                resources, phoneCursor.getInt(1), phoneCursor.getString(2)
                            ).toString().ifBlank { "Telefone" }
                            phones.add(ContactPhone(number, label, phoneCursor.getInt(3) != 0))
                        }
                    }
                    if (phones.isNotEmpty() && !found.containsKey(normalizedName)) {
                        found[normalizedName] = ContactChoice(name, phones)
                    }
                }
            }
            val matches = found.values.toList()
            when (matches.size) {
                0 -> {
                    pendingMessageRecipientName = recipient
                    pendingMessageWhatsAppPackage = packageName
                    awaitingMessageRecipientRetry = true
                    updateStatus("Não localizei '$recipient'. Diga novamente o nome, tente apenas o primeiro nome ou sobrenome, ou diga cancelar.")
                    speakAndListenForProfile("Não localizei esse contato. Diga novamente o nome, tente primeiro nome ou sobrenome, ou diga cancelar.")
                }
                1 -> prepareMessageForContact(matches.first())
                else -> {
                    pendingMessageRecipientName = recipient
                    pendingMessageWhatsAppPackage = packageName
                    messageContactChoices = matches
                    awaitingMessageContactChoice = true
                    val labels = matches.mapIndexed { index, item -> "${index + 1}. ${item.name}" }
                    updateStatus(
                        "Encontrei ${matches.size} contatos relacionados a '$recipient'. " +
                            "Escolha o destinatário correto tocando no nome ou dizendo o número/nome completo:\\n" +
                            labels.joinToString("\n")
                    )
                    AlertDialog.Builder(this)
                        .setTitle("Qual contato você deseja?")
                        .setItems(labels.toTypedArray()) { _, which ->
                            if (which in messageContactChoices.indices) {
                                val selected = messageContactChoices[which]
                                awaitingMessageContactChoice = false
                                messageContactChoices = emptyList()
                                prepareMessageForContact(selected)
                            }
                        }
                        .setNegativeButton("Cancelar") { _, _ ->
                            awaitingMessageContactChoice = false
                            messageContactChoices = emptyList()
                            pendingMessageRecipientName = null
                            pendingMessageWhatsAppPackage = null
                            updateStatus("Seleção cancelada. Nenhuma mensagem foi preparada.")
                        }
                        .show()
                    speakAndListenForProfile(
                        "Encontrei ${matches.size} contatos relacionados a $recipient. " +
                            "Escolha na tela ou diga o número da opção ou o nome completo."
                    )
                }
            }
        } catch (_: SecurityException) {
            updateStatus("O Android não autorizou a leitura dos contatos. Nenhuma mensagem foi preparada.")
            speak("Não tenho autorização para consultar os contatos.")
        } catch (_: Exception) {
            updateStatus("Não consegui consultar a agenda. Nenhuma mensagem foi preparada.")
            speak("Não consegui consultar seus contatos.")
        }
    }

    private fun prepareMessageForContact(contact: ContactChoice) {
        val selectedPhone = contact.phones.firstOrNull { it.isPrimary } ?: contact.phones.firstOrNull()
        if (selectedPhone == null) {
            updateStatus("O contato não possui telefone disponível. Nenhuma conversa foi aberta.")
            speak("Esse contato não possui telefone disponível.")
            return
        }
        pendingMessageRecipientName = contact.name
        pendingMessageRecipientNumber = selectedPhone.number
        pendingMessageDraft.clear()
        awaitingMessageDictation = true
        finishMessageButton.visibility = android.view.View.VISIBLE
        updateStatus("Destinatário selecionado: ${contact.name}. Agora dite a mensagem. Você pode fazer pausas; diga ‘finalizar mensagem’ quando terminar.")
        speakAndListenForProfile(
            "Destinatário selecionado: ${contact.name}. " +
                "Vou usar o telefone ${selectedPhone.label}. Dite sua mensagem. Pode fazer pausas e continuar; quando terminar, diga finalizar mensagem."
        )
    }

    private fun finishMessageDictation() {
        if (!awaitingMessageDictation) return
        awaitingMessageDictation = false
        finishMessageButton.visibility = android.view.View.GONE
        // Invalida callbacks da sessão de voz ativa antes de interrompê-la.
        speechSessionId++
        speechRecognizer?.cancel()
        val completeMessage = pendingMessageDraft.toString().trim()
        if (completeMessage.isBlank()) {
            updateStatus("Nenhum texto foi reconhecido. Dite a mensagem novamente ou cancele.")
            awaitingMessageDictation = true
            finishMessageButton.visibility = android.view.View.VISIBLE
            startListening()
            return
        }
        reviewWhatsAppMessageWithQwen(
            pendingMessageRecipientName.orEmpty(),
            pendingMessageRecipientNumber.orEmpty(),
            pendingMessageWhatsAppPackage ?: "com.whatsapp",
            pendingMessageProfileIndex ?: 0,
            completeMessage
        )
    }

    // Ajuste conservador inteiramente local: não envia texto para a internet e não
    // troca palavras, nomes, números ou sentido. É formatação, não correção gramatical completa.
    private fun refineDictatedTextLocally(input: String): String {
        var value = input.replace(Regex("\\s+"), " ").trim()
        if (value.isBlank()) return value
        value = value.replace(Regex("\\s+([,.;!?])"), "$1")
            .replace(Regex("([,.;!?])(?=\\S)"), "$1 ")
        val first = value.firstOrNull()
        if (first != null && first.isLetter()) {
            value = first.uppercaseChar() + value.substring(1)
        }
        if (value.lastOrNull() !in listOf('.', '!', '?')) value += "."
        return value
    }


    private fun reviewWhatsAppMessageWithQwen(name: String, rawNumber: String, packageName: String, profileIndex: Int, original: String) {
        ensureQwenAndReview(original) { reviewed, aiSucceeded ->
            showWhatsAppMessageReview(name, rawNumber, packageName, profileIndex, original, reviewed, aiSucceeded)
        }
    }

    private fun ensureQwenAndReview(original: String, callback: (String, Boolean) -> Unit) {
        if (localQwen.isModelInstalled()) { runQwenReview(original, callback); return }
        AlertDialog.Builder(this)
            .setTitle("Instalar inteligência artificial local")
            .setMessage("A AURORA precisa baixar o Qwen3 1.7B (aproximadamente 977 MB). O modelo ficará armazenado no aparelho e fará as correções sem enviar suas mensagens para servidores. Recomendamos Wi-Fi e pelo menos 1,3 GB livres.")
            .setNegativeButton("Agora não", null)
            .setPositiveButton("Baixar e revisar") { _, _ ->
                val progress = android.app.ProgressDialog(this).apply {
                    setTitle("Instalando Qwen3")
                    setMessage("Baixando o modelo de inteligência artificial…")
                    setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
                    max = 100
                    setCancelable(false)
                    show()
                }
                localQwen.downloadModel(
                    onProgress = { percent, detail -> progress.progress = percent; progress.setMessage("Baixando Qwen3… $detail") },
                    onComplete = { result ->
                        progress.dismiss()
                        result.fold(
                            onSuccess = { runQwenReview(original, callback) },
                            onFailure = { failure ->
                                updateStatus("Não foi possível instalar a IA local: ${failure.message}")
                                AlertDialog.Builder(this).setTitle("IA não instalada")
                                    .setMessage("${failure.message}\n\nO texto original foi preservado.")
                                    .setPositiveButton("Usar texto original") { _, _ -> callback(original, false) }
                                    .setNegativeButton("Cancelar", null).show()
                            }
                        )
                    }
                )
            }.show()
    }


    private fun askQwenForGeneralResponse(userText: String) {
        if (!localQwen.isModelInstalled()) {
            AlertDialog.Builder(this)
                .setTitle("Instalar inteligência artificial local")
                .setMessage("Para conversar com a AURORA, o Qwen3 1.7B precisa estar instalado no aparelho (aproximadamente 977 MB). O processamento é local.")
                .setNegativeButton("Agora não", null)
                .setPositiveButton("Baixar Qwen3") { _, _ ->
                    val progress = android.app.ProgressDialog(this).apply {
                        setTitle("Instalando Qwen3")
                        setMessage("Baixando o modelo local…")
                        setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
                        max = 100
                        setCancelable(false)
                        show()
                    }
                    localQwen.downloadModel(
                        onProgress = { percent, detail -> progress.progress = percent; progress.setMessage("Qwen3… $detail") },
                        onComplete = { result ->
                            progress.dismiss()
                            result.fold(
                                onSuccess = { requestQwenResponse(userText) },
                                onFailure = { failure ->
                                    updateStatus("Não foi possível instalar a IA local: ${failure.message}")
                                    speak("Não foi possível instalar a inteligência artificial local.")
                                }
                            )
                        }
                    )
                }.show()
            return
        }
        requestQwenResponse(userText)
    }

    private fun requestQwenResponse(userText: String) {
        updateStatus("AURORA está pensando com o Qwen3 local…")
        listenButton.isEnabled = false
        localQwen.chat(userText) { result ->
            listenButton.isEnabled = true
            result.fold(
                onSuccess = { answer ->
                    // A saída do modelo é SEMPRE tratada como texto. O Qwen nunca
                    // pode chamar handleCommand nem abrir aplicativos por inferência.
                    val safeAnswer = answer
                        .removePrefix("CHAT:")
                        .trim()
                        .ifBlank { "Não consegui formular uma resposta. Pode reformular a pergunta?" }
                    commandText.text = "AURORA: $safeAnswer"
                    updateStatus("Resposta local pelo Qwen3 — backend: ${localQwen.backendDescription()}.")
                    speakAndResumeListening(safeAnswer)
                },
                onFailure = { failure ->
                    updateStatus("Falha na conversa com o Qwen3: ${failure.message ?: "erro desconhecido"}")
                    speak("Não consegui responder agora. Verifique se o modelo local está instalado e tente novamente.")
                }
            )
        }
    }

    private fun isAllowedQwenRoute(candidate: String): Boolean {
        val value = candidate.trim().lowercase(Locale("pt", "BR"))
        if (value.isBlank() || value.length > 220 || isBankingAppRequest(value)) return false
        return value == "abrir waze" || value == "abrir whatsapp" ||
            value == "abrir whatsapp perfil 1" || value == "abrir whatsapp perfil 2" ||
            value.startsWith("navegar para ") || value.startsWith("rota para ") ||
            value.startsWith("enviar mensagem para ") || value.startsWith("mande mensagem para ") ||
            value.startsWith("preparar mensagem:") || value.startsWith("corrigir mensagem:") ||
            value.startsWith("ligar para ") || value.startsWith("ligue para ")
    }

    private fun runQwenReview(original: String, callback: (String, Boolean) -> Unit) {
        updateStatus("Qwen3 está revisando sua mensagem localmente…")
        val progress = android.app.ProgressDialog(this).apply {
            setMessage("A inteligência artificial está corrigindo o texto no aparelho…")
            setCancelable(false)
            show()
        }
        localQwen.review(original) { result ->
            progress.dismiss()
            result.fold(
                onSuccess = { callback(it, true) },
                onFailure = { failure ->
                    updateStatus("A revisão inteligente falhou. O texto original foi preservado.")
                    AlertDialog.Builder(this).setTitle("Não foi possível concluir a revisão")
                        .setMessage("${failure.message}\n\nNenhuma mensagem foi enviada.")
                        .setPositiveButton("Usar texto original") { _, _ -> callback(original, false) }
                        .setNegativeButton("Cancelar", null).show()
                }
            )
        }
    }

    private fun showWhatsAppMessageReview(
        name: String, rawNumber: String, packageName: String, profileIndex: Int,
        original: String, reviewed: String, aiSucceeded: Boolean
    ) {
        val preview = android.widget.EditText(this).apply {
            setText(reviewed); minLines = 4; maxLines = 12; textSize = 17f
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Mensagem para $name")
            .setMessage(if (aiSucceeded)
                "Revisão inteligente Qwen3 concluída no aparelho. Confira o texto. A AURORA não envia automaticamente."
                else "A revisão inteligente não foi concluída. O texto original foi preservado. Confira antes de continuar.")
            .setView(preview)
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Usar original", null)
            .setPositiveButton("Abrir conversa", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { clearPendingMessageState(); dialog.dismiss() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                preview.setText(original); preview.setSelection(preview.text.length)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val approved = preview.text.toString().trim()
                if (approved.isBlank()) { preview.error = "A mensagem não pode ficar vazia."; return@setOnClickListener }
                openApprovedWhatsAppConversation(name, rawNumber, packageName, profileIndex, approved)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun openApprovedWhatsAppConversation(name: String, rawNumber: String, packageName: String, profileIndex: Int, approvedText: String) {
        if (keyguardManager.isKeyguardLocked) { updateStatus("Ação bloqueada: desbloqueie o aparelho antes de abrir o WhatsApp."); return }
        if (profileIndex == 1) {
            val prefs = getSharedPreferences("aurora_settings", MODE_PRIVATE)
            val component = prefs.getString("profile_2_component", null)?.let { android.content.ComponentName.unflattenFromString(it) }
            val savedUser = prefs.getString("profile_2_user_handle", null)
            if (component == null || savedUser.isNullOrBlank()) {
                updateStatus("O WhatsApp 2 não está vinculado. Nenhuma conversa foi aberta."); return
            }
            try {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Mensagem para $name", approvedText))
                val launcherApps = getSystemService(LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
                val targetUser = launcherApps.profiles.firstOrNull { it.toString() == savedUser }
                    ?: error("O perfil Android selecionado não está disponível.")
                launcherApps.startMainActivity(component, targetUser, null, null)
                updateStatus("WhatsApp 2 aberto e texto copiado. Localize $name e cole a mensagem. O Android/Samsung não oferece API pública para abrir diretamente uma conversa no perfil clonado.")
                speak("Abri o WhatsApp dois e copiei a mensagem. Localize o contato e cole o texto. Nenhuma mensagem foi enviada.")
                clearPendingMessageState()
            } catch (failure: Exception) {
                updateStatus("Não consegui abrir o perfil 2. Nenhuma mensagem foi enviada: ${failure.message}")
            }
            return
        }
        val digits = rawNumber.filter { it.isDigit() }
        if (digits.isBlank()) { updateStatus("O telefone do contato está inválido. Nenhuma conversa foi aberta."); return }
        val international = if (digits.startsWith("55")) digits else "55$digits"
        val targetPackage = if (packageName == "com.whatsapp.w4b") "com.whatsapp.w4b" else "com.whatsapp"
        val uri = Uri.parse("https://wa.me/$international?text=${Uri.encode(approvedText)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(targetPackage)
        try {
            if (intent.resolveActivity(packageManager) == null) {
                updateStatus("O WhatsApp selecionado não conseguiu abrir a conversa. Nenhum outro perfil será aberto automaticamente."); return
            }
            startActivity(intent)
            updateStatus("Conversa de $name aberta no perfil selecionado com o texto preenchido. Confira e toque manualmente em Enviar.")
            speak("Conversa aberta. Confira a mensagem e toque em enviar quando estiver pronto.")
            clearPendingMessageState()
        } catch (_: Exception) {
            updateStatus("Não foi possível abrir a conversa no perfil selecionado. Nenhuma mensagem foi enviada.")
        }
    }

    private fun clearPendingMessageState() {
        pendingMessageRecipientName = null
        pendingMessageRecipientNumber = null
        pendingMessageWhatsAppPackage = null
        pendingMessageProfileIndex = null
        pendingMessageDraft.clear()
    }



    private fun showMessageReview(message: String) {
        ensureQwenAndReview(message) { reviewed, aiSucceeded ->
            val preview = android.widget.EditText(this).apply {
                setText(reviewed)
                minLines = 4
                textSize = 17f
                setSelection(text.length)
            }
            AlertDialog.Builder(this)
                .setTitle("Revisão inteligente da mensagem")
                .setMessage(if (aiSucceeded) "Qwen3 revisou o texto localmente. Confira antes de copiar."
                    else "A IA não concluiu a revisão. O texto original foi preservado.")
                .setView(preview)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Copiar texto") { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Mensagem revisada", preview.text.toString()))
                    updateStatus("Texto copiado. A AURORA não abriu nenhum outro aplicativo.")
                }
                .show()
        }
    }

    private fun speakAndResumeListening(message: String) {
        val engine = tts
        if (engine == null) {
            speak(message)
            return
        }
        conversationAutoListen = true
        recognitionRetryCount = 0
        val utteranceToken = ++ttsGeneration
        val utteranceId = "aurora-answer-$utteranceToken"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onError(utteranceId: String?) {
                runOnUiThread {
                    if (utteranceId == "aurora-answer-$utteranceToken" &&
                        utteranceToken == ttsGeneration && conversationAutoListen && !hasPendingVoiceChoice()) {
                        window.decorView.postDelayed({
                            if (utteranceToken == ttsGeneration && conversationAutoListen) startListening()
                        }, VoiceTiming.AFTER_TTS_DELAY_MS)
                    }
                }
            }
            override fun onDone(utteranceId: String?) {
                runOnUiThread {
                    if (utteranceId == "aurora-answer-$utteranceToken" &&
                        utteranceToken == ttsGeneration) {
                        window.decorView.postDelayed({
                            if (utteranceToken == ttsGeneration && conversationAutoListen && !hasPendingVoiceChoice()) startListening()
                        }, VoiceTiming.AFTER_TTS_DELAY_MS)
                    }
                }
            }
        })
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun updateStatus(message: String) {
        statusText.text = message
    }

    private fun speak(message: String) {
        val engine = tts ?: return
        // Uma fala nova substitui a anterior e invalida retomadas antigas do microfone.
        ttsGeneration++
        conversationAutoListen = false
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "aurora-response-$ttsGeneration")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("pt", "BR")
            tts?.setSpeechRate(0.96f)
            tts?.setPitch(1.0f)
        } else {
            updateStatus("O mecanismo de voz do Android não foi inicializado corretamente.")
        }
    }

    override fun onDestroy() {
        conversationAutoListen = false
        speechSessionId++
        speechRecognizer?.destroy()
        localQwen.close()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startListening()
        } else if (requestCode == 1001) {
            updateStatus("Permissão de microfone negada. O comando por voz não pode funcionar.")
        } else if (requestCode == 1002) {
            val contactName = pendingDialContactName
            pendingDialContactName = null
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && !contactName.isNullOrBlank()) {
                openContactDialer(contactName)
            } else {
                updateStatus("Permissão de contatos negada. Não consigo localizar o contato sem acesso à agenda.")
            }
        } else if (requestCode == 1004) {
            val recipient = pendingMessageRecipientName
            val packageName = pendingMessageWhatsAppPackage ?: "com.whatsapp"
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && !recipient.isNullOrBlank()) {
                beginWhatsAppMessage(recipient, packageName)
            } else {
                pendingMessageRecipientName = null
                pendingMessageWhatsAppPackage = null
                pendingMessageProfileIndex = null
                updateStatus("Permissão de contatos negada. Nenhuma mensagem foi preparada.")
                speak("Sem permissão para consultar os contatos, não posso preparar a mensagem.")
            }
        }
    }
}
