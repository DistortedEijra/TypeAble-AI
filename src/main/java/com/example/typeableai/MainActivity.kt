package com.example.typeableai

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var editText: EditText
    private lateinit var suggestionsList: ListView
    private lateinit var speakButton: Button
    private lateinit var voiceButton: Button
    private lateinit var tts: TextToSpeech

    private var wordDictionary: List<String> = listOf()
    private var bigramModel: Map<String, Map<String, Int>> = mapOf()


    // Suggestions adapter
    private lateinit var suggestionsAdapter: ArrayAdapter<String>

    private val voiceActivityResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val data: Intent? = result.data
            val results = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = results?.get(0)
            if (spokenText != null) {
                val currentText = editText.text.toString()
                val newText = if (currentText.isEmpty()) spokenText else "$currentText $spokenText"
                editText.setText(newText)
                editText.setSelection(newText.length)
            }
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            startVoiceRecognition()
        } else {
            Toast.makeText(this, "Permission to record audio denied", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        editText = findViewById(R.id.edit_text)
        suggestionsList = findViewById(R.id.suggestions_list)
        speakButton = findViewById(R.id.speak_button)
        voiceButton = findViewById(R.id.voice_button)

        // Disable UI until initialization is complete
        editText.isEnabled = false
        speakButton.isEnabled = false
        voiceButton.isEnabled = false

        // Accessibility enhancements
        editText.textSize = 24f  // Large text
        editText.setTextColor(ContextCompat.getColor(this, android.R.color.black))
        editText.setBackgroundColor(ContextCompat.getColor(this, android.R.color.white))

        // Load the dictionary from assets in the background
        lifecycleScope.launch {
            loadDictionaryInBackground()
            trainNlpModelInBackground()
            // Enable UI elements after dictionary is loaded
            withContext(Dispatchers.Main) {
                editText.isEnabled = true
                voiceButton.isEnabled = true
                Toast.makeText(this@MainActivity, "Ready to type!", Toast.LENGTH_SHORT).show()
            }
        }

        // Prompt user to select a TTS engine
        promptForTtsEngine()

        // Suggestions adapter
        suggestionsAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        suggestionsList.adapter = suggestionsAdapter

        // Click on suggestion to insert
        suggestionsList.setOnItemClickListener { _, _, position, _ ->
            val selectedWord = suggestionsAdapter.getItem(position)
            insertSuggestion(selectedWord)
        }

        // TextWatcher for prediction and autocorrect
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (count > 0 && s?.get(start + count - 1) == ' ') {
                    // Autocorrect last word when space is pressed
                    autocorrectLastWord()
                }
            }

            override fun afterTextChanged(s: Editable?) {
                val text = s.toString()
                if (text.endsWith(" ") || text.isEmpty()) {
                    val words = text.trim().split(" ")
                    if (words.isNotEmpty()) {
                        predictNextWords(words.last())
                    } else {
                        suggestionsList.visibility = View.GONE
                    }
                } else {
                    // Predict words based on current prefix
                    updateCompletionSuggestions(text)
                }
            }
        })

        // Speak button
        speakButton.setOnClickListener {
            val text = editText.text.toString()
            if (text.isNotEmpty()) {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
            } else {
                Toast.makeText(this, "No text to speak", Toast.LENGTH_SHORT).show()
            }
        }

        // Voice button
        voiceButton.setOnClickListener {
            when {
                ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED -> {
                    startVoiceRecognition()
                }
                else -> {
                    requestPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }

    private fun promptForTtsEngine() {
        val engines = packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .map { it.serviceInfo.packageName to it.loadLabel(packageManager).toString() }

        when {
            engines.isEmpty() -> {
                Toast.makeText(this, "No TTS engine found on this device.", Toast.LENGTH_LONG).show()
            }
            engines.size == 1 -> {
                initializeTts(engines.first().first)
            }
            else -> {
                val engineLabels = engines.map { it.second }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Select a Text-to-Speech Engine")
                    .setItems(engineLabels) { _, which ->
                        val selectedPackageName = engines[which].first
                        initializeTts(selectedPackageName)
                    }
                    .setOnCancelListener {
                        Toast.makeText(this, "No TTS engine selected. Speak feature is disabled.", Toast.LENGTH_LONG).show()
                    }
                    .show()
            }
        }
    }

    private fun initializeTts(packageName: String) {
        tts = TextToSpeech(this, this, packageName)
    }

    private fun startVoiceRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak now...")
        try {
            voiceActivityResultLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Speech recognition not available", Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun loadDictionaryInBackground() {
        withContext(Dispatchers.IO) {
            try {
                assets.open("words.txt").use { inputStream ->
                    BufferedReader(InputStreamReader(inputStream)).use { reader ->
                        wordDictionary = reader.readLines()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Failed to load dictionary", Toast.LENGTH_SHORT).show()
                    Log.e("Dictionary", "Error loading words.txt", e)
                }
            }
        }
    }

    private suspend fun trainNlpModelInBackground() {
        withContext(Dispatchers.IO) {
            try {
                val model = mutableMapOf<String, MutableMap<String, Int>>()
                assets.open("corpus.txt").use { inputStream ->
                    BufferedReader(InputStreamReader(inputStream)).use { reader ->
                        reader.readLines().forEach { line ->
                            val words = line.lowercase().split(" ").filter { it.isNotBlank() }
                            if (words.size >= 2) {
                                for (i in 0 until words.size - 1) {
                                    val currentWord = words[i]
                                    val nextWord = words[i + 1]
                                    val followers = model.getOrPut(currentWord) { mutableMapOf() }
                                    followers[nextWord] = (followers[nextWord] ?: 0) + 1
                                }
                            }
                        }
                    }
                }
                bigramModel = model
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Failed to train prediction model", Toast.LENGTH_SHORT).show()
                    Log.e("NLP", "Error training model", e)
                }
            }
        }
    }

    private fun updateCompletionSuggestions(text: String) {
        val currentWord = getCurrentWord(text)
        if (currentWord.isNotEmpty()) {
            // Move filtering to a background thread to avoid blocking the UI
            lifecycleScope.launch(Dispatchers.Default) {
                val filtered = wordDictionary.filter { it.startsWith(currentWord, ignoreCase = true) }
                withContext(Dispatchers.Main) {
                    // Check that the word hasn't changed since we started filtering
                    if (getCurrentWord(editText.text.toString()) == currentWord) {
                        suggestionsAdapter.clear()
                        suggestionsAdapter.addAll(filtered)
                        suggestionsAdapter.notifyDataSetChanged()
                        suggestionsList.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
                    }
                }
            }
        } else {
            suggestionsList.visibility = View.GONE
        }
    }

    private fun predictNextWords(context: String) {
        if (bigramModel.isEmpty()) return

        lifecycleScope.launch(Dispatchers.Default) {
            val nextWordFrequencies = bigramModel[context.lowercase()] ?: mapOf()
            val predictions = nextWordFrequencies.entries
                .sortedByDescending { it.value }
                .map { it.key }

            withContext(Dispatchers.Main) {
                suggestionsAdapter.clear()
                suggestionsAdapter.addAll(predictions)
                suggestionsAdapter.notifyDataSetChanged()
                suggestionsList.visibility = if (predictions.isNotEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun getCurrentWord(text: String): String {
        if (text.isEmpty() || text.last() == ' ') return ""
        val lastSpace = text.lastIndexOf(' ')
        return text.substring(lastSpace + 1)
    }

    private fun insertSuggestion(word: String?) {
        if (word == null) return
        val text = editText.text.toString()

        if (text.endsWith(" ")) {
            // It's a prediction, insert the whole word
            editText.append("$word ")
        } else {
            // It's a completion, complete the current word
            val currentWord = getCurrentWord(text)
            val replacement = word.substring(currentWord.length)
            editText.text.insert(editText.selectionStart, "$replacement ")
        }
        suggestionsList.visibility = View.GONE
    }


    private fun autocorrectLastWord() {
        val text = editText.text.toString().trim()
        if (text.isEmpty()) return
        val words = text.split(" ")
        val lastWord = words.last()

        lifecycleScope.launch(Dispatchers.Default) {
            // Simple autocorrect: Check if in dictionary, else suggest closest (basic Levenshtein-like)
            if (!wordDictionary.contains(lastWord.lowercase())) {
                val suggestion = findClosestWord(lastWord)
                if (suggestion != null) {
                    withContext(Dispatchers.Main) {
                        val currentText = editText.text.toString()
                        // a check to make sure we are still correcting the right word
                        if (currentText.trim().endsWith(lastWord)) {
                            val correctedText = currentText.dropLast(lastWord.length) + suggestion
                            editText.setText(correctedText)
                            editText.setSelection(correctedText.length)
                            Toast.makeText(this@MainActivity, "Autocorrected to: $suggestion", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun findClosestWord(word: String): String? {
        // Basic closest word finder (edit distance 1-2)
        return wordDictionary.minByOrNull { levenshteinDistance(word.lowercase(), it.lowercase()) }
    }

    // Simple Levenshtein distance for autocorrect
    private fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = Array(s1.length + 1) { IntArray(s2.length + 1) }
        for (i in 0..s1.length) dp[i][0] = i
        for (j in 0..s2.length) dp[0][j] = j
        for (i in 1..s1.length) {
            for (j in 1..s2.length) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[s1.length][s2.length]
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts.setLanguage(Locale.US)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                Toast.makeText(this, "TTS language not supported by this engine", Toast.LENGTH_SHORT).show()
                Log.e("TTS", "Language (US) not supported or missing data.")
            } else {
                speakButton.isEnabled = true
            }
        } else {
            Toast.makeText(this, "The selected TTS engine failed to initialize.", Toast.LENGTH_LONG).show()
            Log.e("TTS", "TTS Initialization failed with status: $status")
        }
    }

    override fun onDestroy() {
        if (this::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }
}
