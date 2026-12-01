package br.com.auroraia.assistente

import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.Environment
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Qwen3 1.7B INT4 is downloaded on demand and runs entirely on-device.
 * A single executor owns the LiteRT-LM Engine and all inference operations.
 */
class LocalQwenAssistant(context: Context) {
    companion object {
        const val MODEL_FILE = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"
        const val MODEL_BYTES_MIN = 900L * 1024L * 1024L
        const val MODEL_EXPECTED_BYTES = 977184032L
        const val MODEL_SHA256 = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8"
        // Revision pinned to the original Xet object whose SHA-256 and size are published by Hugging Face.
        const val MODEL_URL =
            "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/87603f0ff3fe74b9b77ed0477edb773b4b596f32/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm?download=true"
    }

    private val appContext = context.applicationContext
    private val modelFile = File(File(appContext.filesDir, "aurora_models"), MODEL_FILE)
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: Engine? = null
    private var chatConversation: Conversation? = null
    @Volatile private var activeBackend: String = "Ainda não inicializado"

    fun backendDescription(): String = activeBackend
    @Volatile private var verifiedModelLastModified: Long = -1L

    @Synchronized
    fun isModelInstalled(): Boolean {
        if (!modelFile.isFile || modelFile.length() != MODEL_EXPECTED_BYTES) return false
        val stamp = modelFile.lastModified()
        if (stamp == verifiedModelLastModified) return true
        val valid = try { sha256(modelFile).equals(MODEL_SHA256, ignoreCase = true) } catch (_: Exception) { false }
        verifiedModelLastModified = if (valid) stamp else -1L
        return valid
    }

    fun modelPath(): String = modelFile.absolutePath

    /** Preloads the model off the UI thread so the first spoken question does not pay initialization cost. */
    fun preload() {
        worker.execute {
            try {
                if (isModelInstalled()) ensureEngine()
            } catch (_: Throwable) {
                // The first actual request will retry through the same GPU-to-CPU fallback.
            }
        }
    }

    private fun ensureEngine(): Engine {
        engine?.let { return it }
        val cache = appContext.cacheDir.absolutePath
        // The Qwen INT4 artifact is optimized for OpenCL GPU. Fall back to CPU
        // automatically on devices where the GPU delegate cannot initialize.
        try {
            val gpuEngine = Engine(
                EngineConfig(modelPath = modelFile.absolutePath, backend = Backend.GPU(), cacheDir = cache)
            )
            gpuEngine.initialize()
            engine = gpuEngine
            activeBackend = "GPU"
            return gpuEngine
        } catch (_: Throwable) {
            // Do not close an Engine whose initialize() failed (LiteRT-LM lifecycle requirement).
        }
        val cpuEngine = Engine(
            EngineConfig(modelPath = modelFile.absolutePath, backend = Backend.CPU(), cacheDir = cache)
        )
        cpuEngine.initialize()
        engine = cpuEngine
        activeBackend = "CPU (fallback: GPU indisponível)"
        return cpuEngine
    }

    fun downloadModel(
        onProgress: (Int, String) -> Unit,
        onComplete: (Result<File>) -> Unit
    ) {
        worker.execute {
            var publicDownloadUri: Uri? = null
            try {
                if (isModelInstalled() && sha256(modelFile) == MODEL_SHA256) {
                    mainHandler.post { onProgress(100, "Modelo já instalado e verificado.") }
                    mainHandler.post { onComplete(Result.success(modelFile)) }
                    return@execute
                }

                val parent = modelFile.parentFile ?: error("Diretório interno do modelo indisponível.")
                if (!parent.exists() && !parent.mkdirs()) error("Não foi possível criar a pasta interna da IA.")
                val storagePath = appContext.getExternalFilesDir(null)?.absolutePath ?: parent.absolutePath
                val available = StatFs(storagePath).availableBytes
                val required = MODEL_EXPECTED_BYTES + 350L * 1024L * 1024L
                if (available < required) {
                    error("Espaço insuficiente. Libere pelo menos 1,3 GB no armazenamento do aparelho.")
                }

                val partial = File(parent, "$MODEL_FILE.part")
                var verified = false
                var lastFailure = "Falha desconhecida no download."

                // Salva em Downloads/AURORA IA, visível no app Meus Arquivos.
                // Após SHA-256, copia para a área privada usada pelo LiteRT-LM.
                for (attempt in 1..3) {
                    publicDownloadUri?.let { appContext.contentResolver.delete(it, null, null) }
                    publicDownloadUri = null
                    if (partial.exists()) partial.delete()

                    try {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, MODEL_FILE)
                            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AURORA IA")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        publicDownloadUri = appContext.contentResolver.insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                        ) ?: error("O Android não permitiu criar o arquivo na pasta Downloads.")

                        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 30000
                            readTimeout = 120000
                            instanceFollowRedirects = true
                            requestMethod = "GET"
                            setRequestProperty("User-Agent", "AURORA-IA-Android")
                            setRequestProperty("Accept", "application/octet-stream")
                            setRequestProperty("Accept-Encoding", "identity")
                            setRequestProperty("Cache-Control", "no-cache")
                        }

                        try {
                            connection.connect()
                            val response = connection.responseCode
                            if (response !in 200..299) error("Servidor do modelo respondeu HTTP $response.")
                            val contentType = connection.contentType.orEmpty().lowercase()
                            if (contentType.contains("text/html") || contentType.contains("application/json")) {
                                error("O servidor retornou uma página ou resposta de erro, não o arquivo do modelo.")
                            }
                            val total = connection.contentLengthLong
                            if (total > 0L && total != MODEL_EXPECTED_BYTES) {
                                error("Tamanho informado pelo servidor diferente do modelo oficial ($total bytes).")
                            }

                            val output = appContext.contentResolver.openOutputStream(publicDownloadUri!!, "w")
                                ?: error("Não foi possível gravar o modelo na pasta Downloads.")
                            connection.inputStream.use { input ->
                                output.use { stream ->
                                    val buffer = ByteArray(256 * 1024)
                                    var downloaded = 0L
                                    var lastPercent = -1
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        stream.write(buffer, 0, count)
                                        downloaded += count
                                        val percent = ((downloaded * 100) / MODEL_EXPECTED_BYTES)
                                            .toInt().coerceIn(0, 99)
                                        if (percent != lastPercent) {
                                            lastPercent = percent
                                            val detail = "${downloaded / (1024 * 1024)} MB de ${MODEL_EXPECTED_BYTES / (1024 * 1024)} MB (tentativa $attempt/3) — Downloads/AURORA IA"
                                            mainHandler.post { onProgress(percent, detail) }
                                        }
                                    }
                                    stream.flush()
                                }
                            }
                        } finally {
                            connection.disconnect()
                        }

                        val downloadedFile = appContext.contentResolver.openInputStream(publicDownloadUri!!)
                            ?: error("Não foi possível reabrir o arquivo salvo em Downloads para verificar.")
                        val digest = MessageDigest.getInstance("SHA-256")
                        var actualBytes = 0L
                        downloadedFile.buffered().use { input ->
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                actualBytes += count
                                digest.update(buffer, 0, count)
                            }
                        }
                        if (actualBytes != MODEL_EXPECTED_BYTES) {
                            error("Download incompleto em Downloads: recebidos $actualBytes bytes; esperado $MODEL_EXPECTED_BYTES.")
                        }
                        val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                        if (!actualHash.equals(MODEL_SHA256, ignoreCase = true)) {
                            error("SHA-256 divergente. O arquivo em Downloads não passou na verificação de integridade.")
                        }

                        val source = appContext.contentResolver.openInputStream(publicDownloadUri!!)
                            ?: error("Não foi possível ler o modelo validado em Downloads.")
                        source.use { input ->
                            FileOutputStream(partial).use { output ->
                                input.copyTo(output, 1024 * 1024)
                                output.fd.sync()
                            }
                        }
                        if (partial.length() != MODEL_EXPECTED_BYTES || sha256(partial) != MODEL_SHA256) {
                            error("A cópia interna do modelo não passou na verificação de integridade.")
                        }

                        verified = true
                        break
                    } catch (failure: Throwable) {
                        lastFailure = failure.message ?: failure.javaClass.simpleName
                        publicDownloadUri?.let {
                            try { appContext.contentResolver.delete(it, null, null) } catch (_: Exception) {}
                        }
                        publicDownloadUri = null
                        if (partial.exists()) partial.delete()
                        if (attempt < 3) {
                            mainHandler.post {
                                onProgress(0, "Falha na tentativa $attempt/3. Preparando novo download…")
                            }
                            Thread.sleep(1500L * attempt)
                        }
                    }
                }

                if (!verified) error("Não foi possível baixar e validar o modelo após 3 tentativas. $lastFailure")
                // Fecha qualquer Engine que ainda esteja usando o arquivo antigo antes da troca.
                try { chatConversation?.close() } catch (_: Exception) {}
                chatConversation = null
                try { engine?.close() } catch (_: Exception) {}
                engine = null
                verifiedModelLastModified = -1L
                if (modelFile.exists() && !modelFile.delete()) error("Não foi possível substituir o modelo antigo.")
                if (!partial.renameTo(modelFile)) error("Não foi possível finalizar a instalação interna do modelo.")
                verifiedModelLastModified = -1L
                if (!isModelInstalled()) error("O novo Qwen foi instalado, mas falhou na verificação final de compatibilidade e integridade.")

                val publish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                if (publicDownloadUri == null ||
                    appContext.contentResolver.update(publicDownloadUri!!, publish, null, null) <= 0
                ) {
                    error("O modelo foi validado, mas o Android não conseguiu concluir sua publicação na pasta Downloads.")
                }

                mainHandler.post { onProgress(100, "Modelo salvo em Downloads/AURORA IA e instalado na AURORA.") }
                mainHandler.post { onComplete(Result.success(modelFile)) }
            } catch (error: Throwable) {
                publicDownloadUri?.let {
                    try { appContext.contentResolver.delete(it, null, null) } catch (_: Exception) {}
                }
                mainHandler.post { onComplete(Result.failure(error)) }
            }
        }
    }


    private val chatHistory = ArrayDeque<Pair<String, String>>()

    fun chat(userText: String, onComplete: (Result<String>) -> Unit) {
        worker.execute {
            try {
                if (!isModelInstalled()) error("O modelo Qwen3 não está instalado.")
                val activeEngine = ensureEngine()

                val historyText = synchronized(chatHistory) {
                    chatHistory.takeLast(2).joinToString("\n") { (question, answer) ->
                        "U: ${question.take(180)}\nA: ${answer.take(240)}"
                    }
                }
                // O modelo é exclusivamente conversacional. Comandos externos são
                // reconhecidos deterministicamente a partir da fala original em MainActivity.
                val prompt = """
                    Você é AURORA, assistente conversacional em português brasileiro.
                    Responda perguntas e converse com clareza, objetividade e precisão.
                    Você NÃO controla o Android, não abre aplicativos, não navega,
                    não acessa contatos e não envia mensagens nem realiza chamadas.
                    Nunca produza comandos, rotas, instruções de execução ou marcadores
                    como AÇÃO:. Se o usuário pedir uma ação externa, explique que ela
                    deve ser solicitada por um comando explícito reconhecido pelo aplicativo.
                    Não afirme ter executado ações. Não invente fatos; se não souber,
                    diga claramente. Responda somente em linguagem natural.
                    ${if (historyText.isBlank()) "" else "CONTEXTO RECENTE:\n$historyText"}
                    PERGUNTA DO USUÁRIO: $userText
                """.trimIndent()
                val config = ConversationConfig(
                    thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
                    maxOutputToken = if (userText.length < 180) 160 else 320
                )
                val raw = activeEngine.createConversation(config).use { it.sendMessage(prompt).toString().trim() }
                val cleaned = raw.replace(Regex("(?s)<think>.*?</think>"), "").trim()
                if (cleaned.isBlank()) error("O modelo não retornou uma resposta.")
                if (!cleaned.startsWith("AÇÃO:", ignoreCase = true)) {
                    val answer = cleaned.removePrefix("CHAT:").trim()
                    synchronized(chatHistory) {
                        chatHistory.addLast(userText.take(1200) to answer.take(1800))
                        while (chatHistory.size > 6) chatHistory.removeFirst()
                    }
                }
                mainHandler.post { onComplete(Result.success(cleaned)) }
            } catch (error: Throwable) {
                mainHandler.post { onComplete(Result.failure(error)) }
            }
        }
    }

    fun review(
        originalText: String,
        onComplete: (Result<String>) -> Unit
    ) {
        worker.execute {
            try {
                if (!isModelInstalled()) {
                    error("A IA local não está instalada ou o arquivo não passou na verificação. Abra Configurações e instale o modelo.")
                }
                val activeEngine = ensureEngine()

                val prompt = """
                    Você é um revisor profissional de mensagens em português brasileiro.
                    Corrija o texto abaixo para que fique natural, claro e correto.
                    Corrija ortografia, acentuação, gramática, concordância, regência e pontuação.
                    Organize frases e parágrafos quando necessário.
                    Preserve rigorosamente a intenção, todos os fatos, nomes próprios, números,
                    datas, locais, pedidos, perguntas, nível de informalidade e conteúdo original.
                    Não invente informação, não resuma, não omita trechos e não mude o sentido.
                    Se uma expressão for ambígua, preserve a formulação original em vez de adivinhar.
                    Retorne somente a mensagem revisada, sem explicações, títulos, aspas ou comentários.

                    MENSAGEM ORIGINAL:
                    <mensagem>
                    $originalText
                    </mensagem>
                """.trimIndent()

                // O template nativo do Qwen3 neste modelo LiteRT-LM não aceita
                // systemInstruction separado: a renderização falha ao concatenar
                // string com sequência (nativeSendMessage / template:14).
                // Todas as instruções já estão incorporadas ao prompt do usuário.
                val config = ConversationConfig(
                    thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
                    maxOutputToken = 1200
                )
                val revised = activeEngine.createConversation(config).use { conversation ->
                    conversation.sendMessage(prompt).toString().trim()
                }
                val cleaned = revised
                    .replace(Regex("(?s)<think>.*?</think>"), "")
                    .replace(Regex("""^\x60\x60\x60(?:text)?\s*|\s*\x60\x60\x60$"""), "")
                    .trim()
                if (cleaned.isBlank()) error("O modelo não retornou uma revisão utilizável.")
                mainHandler.post { onComplete(Result.success(cleaned)) }
            } catch (error: Throwable) {
                mainHandler.post { onComplete(Result.failure(error)) }
            }
        }
    }

    fun close() {
        worker.execute {
            try {
                chatConversation?.close()
                chatConversation = null
                engine?.close()
            } catch (_: Exception) {
            } finally {
                engine = null
                worker.shutdown()
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
