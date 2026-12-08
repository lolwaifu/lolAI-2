package com.example.chatlocal

import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private var llm: LlmInference? = null
    private lateinit var modelFile: File
    private lateinit var chat: TextView
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var pick: Button
    private lateinit var scroll: ScrollView

    // Abre o seletor de arquivos do Android
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) copyModel(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelFile = File(filesDir, "model.task")
        chat = findViewById(R.id.chat)
        input = findViewById(R.id.input)
        send = findViewById(R.id.send)
        pick = findViewById(R.id.pick)
        scroll = findViewById(R.id.scroll)

        send.isEnabled = false
        pick.setOnClickListener { picker.launch(arrayOf("*/*")) }

        send.setOnClickListener {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@setOnClickListener
            input.setText("")
            ask(text)
        }

        if (modelFile.exists()) {
            loadModel()
        } else {
            append("Nenhum modelo ainda. Toque em \"Escolher arquivo do modelo\" e selecione o .task que você baixou.\n")
        }
    }

    // Copia o modelo para a pasta privada do app (a IA precisa de um caminho de arquivo)
    private fun copyModel(uri: Uri) {
        pick.isEnabled = false
        send.isEnabled = false
        append("Copiando modelo... aguarde, pode levar alguns minutos.\n")
        thread {
            try {
                llm?.close()
                llm = null
                contentResolver.openInputStream(uri)!!.use { src ->
                    modelFile.outputStream().use { dst -> src.copyTo(dst) }
                }
                runOnUiThread { append("Cópia concluída.\n") }
                loadModel()
            } catch (e: Exception) {
                modelFile.delete()
                runOnUiThread {
                    append("Erro ao copiar: ${e.message}\n")
                    pick.isEnabled = true
                }
            }
        }
    }

    private fun loadModel() {
        runOnUiThread {
            pick.isEnabled = false
            append("Carregando modelo... (10 a 40 segundos)\n")
        }
        thread {
            try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(512) // com 4 GB de RAM, mantenha baixo
                    .build()
                llm = LlmInference.createFromOptions(this, options)
                runOnUiThread {
                    append("Pronto! Pode conversar.\n\n")
                    send.isEnabled = true
                    pick.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    append("Erro ao carregar: ${e.message}\n")
                    pick.isEnabled = true
                }
            }
        }
    }

    private fun ask(userText: String) {
        val model = llm ?: return
        send.isEnabled = false
        append("Você: $userText\nIA: ")

        // Formato de chat do Gemma. Para Qwen/Llama, troque ou envie só o texto simples.
        val prompt = "<start_of_turn>user\n$userText<end_of_turn>\n<start_of_turn>model\n"

        model.generateResponseAsync(prompt) { partial, done ->
            runOnUiThread {
                append(partial)
                if (done) {
                    append("\n\n")
                    send.isEnabled = true
                }
            }
        }
    }

    private fun append(s: String) {
        chat.append(s)
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        llm?.close()
        super.onDestroy()
    }
}
