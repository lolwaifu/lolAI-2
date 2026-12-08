package com.example.chatlocal

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
    private lateinit var messages: LinearLayout
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var pick: Button
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) copyModel(uri)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelFile = File(filesDir, "model.task")
        messages = findViewById(R.id.messages)
        input = findViewById(R.id.input)
        send = findViewById(R.id.send)
        pick = findViewById(R.id.pick)
        status = findViewById(R.id.status)
        scroll = findViewById(R.id.scroll)

        input.background = rounded(Color.parseColor("#1B2740"), 24)
        send.background = rounded(Color.parseColor("#4C6FFF"), 24)
        enableSend(false)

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
            setStatus("Sem modelo")
            addNote("Escolha um arquivo de modelo (.task) para começar. Toque em \"Trocar modelo\" no topo.")
        }
    }

    private fun enableSend(on: Boolean) {
        send.isEnabled = on
        send.alpha = if (on) 1f else 0.4f
    }

    private fun setStatus(s: String) {
        status.text = s
    }

    private fun scrollDown() {
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // Aviso centralizado e discreto
    private fun addNote(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#8B96AD"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        messages.addView(tv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scrollDown()
    }

    // Balão de conversa: usuário à direita (azul), IA à esquerda (escuro)
    private fun addBubble(text: String, fromUser: Boolean): TextView {
        val big = dp(20).toFloat()
        val small = dp(5).toFloat()
        val bubble = GradientDrawable().apply {
            if (fromUser) {
                setColor(Color.parseColor("#4C6FFF"))
                cornerRadii = floatArrayOf(big, big, big, big, small, small, big, big)
            } else {
                setColor(Color.parseColor("#1B2740"))
                cornerRadii = floatArrayOf(big, big, big, big, big, big, small, small)
            }
        }
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor(if (fromUser) "#FFFFFF" else "#E8ECF5"))
            textSize = 16f
            setLineSpacing(0f, 1.15f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bubble
            maxWidth = (resources.displayMetrics.widthPixels * 0.8f).toInt()
            setTextIsSelectable(true)
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = dp(6)
            bottomMargin = dp(6)
        }
        messages.addView(tv, lp)
        scrollDown()
        return tv
    }

    // Copia o modelo para a pasta privada do app (a IA precisa de um caminho de arquivo)
    private fun copyModel(uri: Uri) {
        pick.isEnabled = false
        enableSend(false)
        setStatus("Copiando modelo...")
        addNote("Copiando o modelo. Pode levar alguns minutos, não feche o app.")
        thread {
            try {
                llm?.close()
                llm = null
                contentResolver.openInputStream(uri)!!.use { src ->
                    modelFile.outputStream().use { dst -> src.copyTo(dst) }
                }
                loadModel()
            } catch (e: Exception) {
                modelFile.delete()
                runOnUiThread {
                    setStatus("Falha ao copiar")
                    addNote("Não foi possível copiar: ${e.message}")
                    pick.isEnabled = true
                }
            }
        }
    }

    private fun loadModel() {
        runOnUiThread {
            pick.isEnabled = false
            setStatus("Carregando modelo...")
        }
        thread {
            try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(512) // com 4 GB de RAM, mantenha baixo
                    .build()
                llm = LlmInference.createFromOptions(this, options)
                runOnUiThread {
                    setStatus("Pronto, funcionando offline")
                    if (messages.childCount == 0) addNote("Modelo carregado. Pode escrever.")
                    enableSend(true)
                    pick.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setStatus("Falha ao carregar")
                    addNote("Não foi possível carregar o modelo: ${e.message}")
                    pick.isEnabled = true
                }
            }
        }
    }

    private fun ask(userText: String) {
        val model = llm ?: return
        enableSend(false)
        setStatus("Pensando...")
        addBubble(userText, true)
        val reply = addBubble("...", false)
        var first = true

        val prompt = "<|im_start|>user\n$userText<|im_end|>\n<|im_start|>assistant\n"

        model.generateResponseAsync(prompt) { partial, done ->
            runOnUiThread {
                if (first) {
                    reply.text = ""
                    first = false
                }
                reply.append(partial)
                scrollDown()
                if (done) {
                    setStatus("Pronto, funcionando offline")
                    enableSend(true)
                }
            }
        }
    }

    override fun onDestroy() {
        llm?.close()
        super.onDestroy()
    }
}
