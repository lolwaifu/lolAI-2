package com.example.chatlocal

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    // ---------- dados ----------
    private class Msg(val user: Boolean, var text: String)

    private class Chat(val id: Long, var title: String) {
        val msgs = mutableListOf<Msg>()
    }

    private enum class UiState { NO_MODEL, LOADING, READY, GENERATING }

    // ---------- cores do tema ----------
    private val navy = Color.parseColor("#1B2E6B")
    private val ink = Color.parseColor("#14214D")
    private val cream = Color.parseColor("#FBF3DF")
    private val gold = Color.parseColor("#E0A526")

    private val condensed: Typeface by lazy { Typeface.create("sans-serif-condensed", Typeface.NORMAL) }
    private val readyText = "Offline, rodando no seu celular"

    // ---------- estado ----------
    private var llm: LlmInference? = null
    private var activeSession: LlmInferenceSession? = null
    private lateinit var modelFile: File
    private val chats = mutableListOf<Chat>()
    private var current = Chat(System.currentTimeMillis(), "")
    private var state = UiState.NO_MODEL

    private var genId = 0
    private var engineBusy = false
    private var cancelRequested = false
    private var pending: Runnable? = null
    private var liveMsg: Msg? = null
    private var liveView: TextView? = null
    private val handler = Handler(Looper.getMainLooper())

    // ---------- views ----------
    private lateinit var drawer: DrawerLayout
    private lateinit var messages: LinearLayout
    private lateinit var chatList: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var action: ImageButton
    private lateinit var status: TextView

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) copyModel(uri)
    }

    // ---------- utilitarios ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun circle(fill: Int, stroke: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
    }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
    }

    // ---------- ciclo de vida ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modelFile = File(filesDir, "model.task")
        drawer = findViewById(R.id.drawer)
        messages = findViewById(R.id.messages)
        chatList = findViewById(R.id.chat_list)
        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)
        action = findViewById(R.id.action)
        status = findViewById(R.id.status)
        val bg = findViewById<ImageView>(R.id.bg)
        val btnMenu = findViewById<ImageButton>(R.id.btn_menu)
        val btnNew = findViewById<ImageButton>(R.id.btn_new)
        val btnModel = findViewById<Button>(R.id.btn_model)
        val inputBar = findViewById<LinearLayout>(R.id.input_bar)

        // imagem de fundo (sem escalar, para nao estourar a memoria)
        val bgId = resources.getIdentifier("bg_lolai", "drawable", packageName)
        if (bgId != 0) {
            val opts = BitmapFactory.Options().apply { inScaled = false }
            bg.setImageBitmap(BitmapFactory.decodeResource(resources, bgId, opts))
        }

        // visual dos botoes do topo e da barra de digitar
        val topBg = { circle(navy, gold, 2) }
        btnMenu.background = topBg()
        btnNew.background = topBg()
        btnMenu.elevation = dp(6).toFloat()
        btnNew.elevation = dp(6).toFloat()
        inputBar.background = rounded(cream, 30, navy, 2)
        inputBar.elevation = dp(8).toFloat()

        btnMenu.setOnClickListener { drawer.openDrawer(GravityCompat.START) }
        btnNew.setOnClickListener { newChat() }
        btnModel.setOnClickListener {
            drawer.closeDrawer(GravityCompat.START)
            if (state != UiState.LOADING) {
                stopGeneration()
                picker.launch(arrayOf("*/*"))
            }
        }

        action.setOnClickListener {
            when (state) {
                UiState.NO_MODEL -> picker.launch(arrayOf("*/*"))
                UiState.READY -> {
                    val text = input.text.toString().trim()
                    if (text.isNotEmpty()) {
                        input.setText("")
                        ask(text)
                    }
                }
                UiState.GENERATING -> stopGeneration()
                UiState.LOADING -> {}
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawer.isDrawerOpen(GravityCompat.START)) {
                    drawer.closeDrawer(GravityCompat.START)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        loadChats()
        if (chats.isNotEmpty()) current = chats[0]

        if (modelFile.exists()) {
            state = UiState.LOADING
            updateAction()
            renderChat()
            refreshDrawer()
            loadModel()
        } else {
            state = UiState.NO_MODEL
            updateAction()
            renderChat()
            refreshDrawer()
        }
    }

    override fun onDestroy() {
        try { activeSession?.close() } catch (e: Exception) { }
        try { llm?.close() } catch (e: Exception) { }
        super.onDestroy()
    }

    // ---------- botao de acao (enviar / parar) ----------
    private fun updateAction() {
        when (state) {
            UiState.GENERATING -> {
                action.setImageResource(R.drawable.ic_stop)
                action.background = circle(gold)
                action.alpha = 1f
                action.contentDescription = "Parar"
            }
            UiState.READY -> {
                action.setImageResource(R.drawable.ic_send)
                action.background = circle(navy)
                action.alpha = 1f
                action.contentDescription = "Enviar"
            }
            UiState.NO_MODEL -> {
                action.setImageResource(R.drawable.ic_send)
                action.background = circle(navy)
                action.alpha = 0.55f
                action.contentDescription = "Escolher modelo"
            }
            UiState.LOADING -> {
                action.setImageResource(R.drawable.ic_send)
                action.background = circle(navy)
                action.alpha = 0.35f
                action.contentDescription = "Carregando"
            }
        }
        input.hint = if (state == UiState.NO_MODEL) "Toque no botão para escolher o modelo" else "Escreva uma mensagem"
    }

    private fun setStatus(s: String) {
        status.text = s
    }

    private fun scrollDown() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------- balões ----------
    private fun addNote(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            typeface = condensed
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ink)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = rounded(Color.parseColor("#E6FBF3DF"), 18, navy, 1)
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10)
            bottomMargin = dp(10)
        }
        messages.addView(tv, lp)
        scrollDown()
    }

    // usuario: azul-marinho com borda dourada, a direita
    // IA: creme com borda azul, a esquerda
    private fun addBubble(text: String, fromUser: Boolean): TextView {
        val big = dp(20).toFloat()
        val small = dp(4).toFloat()
        val shape = GradientDrawable().apply {
            if (fromUser) {
                setColor(navy)
                setStroke(dp(2), gold)
                cornerRadii = floatArrayOf(big, big, big, big, small, small, big, big)
            } else {
                setColor(cream)
                setStroke(dp(2), navy)
                cornerRadii = floatArrayOf(big, big, big, big, big, big, small, small)
            }
        }
        val tv = TextView(this).apply {
            this.text = text
            typeface = condensed
            textSize = 18f
            setLineSpacing(0f, 1.1f)
            setTextColor(if (fromUser) cream else ink)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = shape
            elevation = dp(3).toFloat()
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            setTextIsSelectable(true)
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (fromUser) Gravity.END else Gravity.START
            topMargin = dp(6)
            bottomMargin = dp(6)
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        messages.addView(tv, lp)
        scrollDown()
        return tv
    }

    private fun renderChat() {
        messages.removeAllViews()
        if (current.msgs.isEmpty()) {
            if (state == UiState.NO_MODEL) {
                addNote("Oi! Para começar, toque no botão ao lado do campo de texto e escolha o arquivo do modelo (.task).")
            } else {
                addNote("Oi! Eu sou a lolAI. Tudo roda aqui no seu celular, sem internet.")
            }
        } else {
            for (m in current.msgs) {
                if (m.text.isNotEmpty()) addBubble(m.text, m.user)
            }
        }
    }

    // ---------- conversas (barra lateral) ----------
    private fun refreshDrawer() {
        chatList.removeAllViews()
        if (chats.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Nenhuma conversa ainda."
                typeface = condensed
                textSize = 16f
                setTextColor(Color.parseColor("#8C14214D"))
                setPadding(dp(22), dp(12), dp(22), dp(12))
            }
            chatList.addView(empty)
            return
        }
        for (c in chats) {
            val selected = c === current
            val item = TextView(this).apply {
                text = if (c.title.isBlank()) "Nova conversa" else c.title
                typeface = condensed
                textSize = 18f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (selected) cream else ink)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                background = rounded(if (selected) navy else Color.TRANSPARENT, 14)
                setOnClickListener { openChat(c) }
                setOnLongClickListener {
                    confirmDelete(c)
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(10), dp(2), dp(10), dp(2)) }
            chatList.addView(item, lp)
        }
    }

    private fun openChat(c: Chat) {
        stopGeneration()
        current = c
        renderChat()
        refreshDrawer()
        drawer.closeDrawer(GravityCompat.START)
    }

    private fun newChat() {
        stopGeneration()
        if (current.msgs.isNotEmpty()) {
            current = Chat(System.currentTimeMillis(), "")
            renderChat()
            refreshDrawer()
        }
        drawer.closeDrawer(GravityCompat.START)
    }

    private fun confirmDelete(c: Chat) {
        AlertDialog.Builder(this)
            .setTitle("Apagar conversa?")
            .setMessage(c.title)
            .setPositiveButton("Apagar") { _, _ ->
                if (c === current) {
                    stopGeneration()
                    current = Chat(System.currentTimeMillis(), "")
                    renderChat()
                }
                chats.remove(c)
                saveChats()
                refreshDrawer()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- salvar / carregar conversas ----------
    private fun saveChats() {
        try {
            val arr = JSONArray()
            for (c in chats) {
                val ms = JSONArray()
                for (m in c.msgs) {
                    ms.put(JSONObject().put("u", m.user).put("t", m.text))
                }
                arr.put(JSONObject().put("id", c.id).put("title", c.title).put("msgs", ms))
            }
            File(filesDir, "chats.json").writeText(arr.toString())
        } catch (e: Exception) {
        }
    }

    private fun loadChats() {
        try {
            val f = File(filesDir, "chats.json")
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val c = Chat(o.getLong("id"), o.getString("title"))
                val ms = o.getJSONArray("msgs")
                for (j in 0 until ms.length()) {
                    val m = ms.getJSONObject(j)
                    c.msgs.add(Msg(m.getBoolean("u"), m.getString("t")))
                }
                chats.add(c)
            }
        } catch (e: Exception) {
        }
    }

    // ---------- modelo ----------
    private fun copyModel(uri: Uri) {
        state = UiState.LOADING
        updateAction()
        setStatus("Copiando modelo...")
        addNote("Copiando o modelo. Pode levar alguns minutos, não feche o app.")
        engineBusy = false
        pending = null
        thread {
            try {
                try { llm?.close() } catch (e: Exception) { }
                llm = null
                contentResolver.openInputStream(uri)!!.use { src ->
                    modelFile.outputStream().use { dst -> src.copyTo(dst) }
                }
                loadModel()
            } catch (e: Exception) {
                modelFile.delete()
                runOnUiThread {
                    state = UiState.NO_MODEL
                    updateAction()
                    setStatus("Falha ao copiar")
                    addNote("Não foi possível copiar o modelo: ${e.message}")
                }
            }
        }
    }

    private fun loadModel() {
        runOnUiThread { setStatus("Carregando modelo...") }
        thread {
            try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(1024)
                    .build()
                llm = LlmInference.createFromOptions(this, options)
                runOnUiThread {
                    state = UiState.READY
                    updateAction()
                    setStatus(readyText)
                    if (current.msgs.isEmpty()) renderChat()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    state = UiState.NO_MODEL
                    updateAction()
                    setStatus("Falha ao carregar")
                    addNote("Não foi possível carregar o modelo: ${e.message}")
                }
            }
        }
    }

    // ---------- conversa com a IA ----------
    private fun ask(userText: String) {
        val model = llm ?: return
        if (current.msgs.isEmpty()) {
            messages.removeAllViews()
            current.title = userText.replace("\n", " ").take(40)
        }
        current.msgs.add(Msg(true, userText))
        addBubble(userText, true)

        val aiMsg = Msg(false, "")
        current.msgs.add(aiMsg)
        val view = addBubble("...", false)

        chats.remove(current)
        chats.add(0, current)
        saveChats()
        refreshDrawer()

        val prompt = buildPrompt(current)

        state = UiState.GENERATING
        updateAction()
        setStatus("Pensando...")
        val myGen = ++genId
        liveMsg = aiMsg
        liveView = view

        val begin = Runnable { runGeneration(model, prompt, myGen, aiMsg, view) }
        if (engineBusy) pending = begin else begin.run()
    }

    // monta o historico no formato do Qwen, limitado para caber na memoria
    private fun buildPrompt(chat: Chat): String {
        val sys = "<|im_start|>system\n" +
            "Você é a lolAI, uma assistente simpática. Responda em português do Brasil, de forma clara e objetiva." +
            "<|im_end|>\n"
        val turns = chat.msgs.dropLast(1)
        val parts = ArrayList<String>()
        var budget = 1400
        for (m in turns.asReversed()) {
            var t = m.text.trim()
            if (t.isEmpty()) continue
            if (t.length > budget) {
                if (parts.isEmpty()) {
                    t = t.takeLast(budget)
                } else {
                    break
                }
            }
            budget -= t.length
            val role = if (m.user) "user" else "assistant"
            parts.add("<|im_start|>" + role + "\n" + t + "<|im_end|>\n")
        }
        parts.reverse()
        return sys + parts.joinToString("") + "<|im_start|>assistant\n"
    }

    private fun runGeneration(model: LlmInference, prompt: String, gen: Int, aiMsg: Msg, view: TextView) {
        engineBusy = true
        cancelRequested = false
        thread {
            try {
                val sOpts = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                    .setTopK(40)
                    .setTemperature(0.7f)
                    .build()
                val session = LlmInferenceSession.createFromOptions(model, sOpts)
                activeSession = session
                session.addQueryChunk(prompt)
                session.generateResponseAsync { partial, done ->
                    runOnUiThread { onChunk(gen, partial, done, aiMsg, view) }
                    if (done) closeSession(session)
                }
            } catch (e: Exception) {
                runOnUiThread { onFail(gen, aiMsg, view, e) }
            }
        }
    }

    private fun closeSession(s: LlmInferenceSession) {
        if (activeSession === s) activeSession = null
        thread {
            try { s.close() } catch (e: Exception
