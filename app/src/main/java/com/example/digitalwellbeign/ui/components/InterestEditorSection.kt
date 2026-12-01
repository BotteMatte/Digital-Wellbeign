package com.example.digitalwellbeign.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.digitalwellbeign.data.local.BatchValidationResult
import com.example.digitalwellbeign.data.local.ManualInterestValidator
import com.example.digitalwellbeign.data.local.TopicValidationResult

/**
 * Componente Compose riusabile per selezionare, aggiungere, modificare e rimuovere macro-interessi.
 * Usa solo `Column` + `FlowRow` (nessuna `LazyColumn` annidata) e controlli testuali/glifi Unicode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestEditorSection(
    initialTopics: List<String>,
    minCount: Int,
    maxCount: Int,
    showCuratedSuggestions: Boolean,
    saveButtonLabel: String,
    requireChanges: Boolean = false,
    enabled: Boolean = true,
    helperNotice: String? = null,
    onCancel: (() -> Unit)? = null,
    onSave: (List<String>) -> BatchValidationResult,
    modifier: Modifier = Modifier
) {
    val sanitizedInitial = remember(initialTopics) {
        initialTopics.map { raw ->
            val normalized = ManualInterestValidator.normalizeTopic(raw)
                .replace("{", "")
                .replace("}", "")
            if (normalized.length > ManualInterestValidator.MAX_TOPIC_LENGTH) {
                normalized.take(ManualInterestValidator.MAX_TOPIC_LENGTH).trimEnd()
            } else {
                normalized
            }
        }.filter { it.isNotEmpty() }
    }

    var topics by remember(sanitizedInitial) { mutableStateOf(sanitizedInitial) }
    var newTopicInput by remember(sanitizedInitial) { mutableStateOf("") }
    var inputError by remember(sanitizedInitial) { mutableStateOf<String?>(null) }
    var editingIndex by remember(sanitizedInitial) { mutableStateOf<Int?>(null) }
    var editingText by remember(sanitizedInitial) { mutableStateOf("") }
    var editError by remember(sanitizedInitial) { mutableStateOf<String?>(null) }
    var saveFeedbackError by remember(sanitizedInitial) { mutableStateOf<String?>(null) }

    val hasChanges = remember(topics, sanitizedInitial) {
        topics.map { ManualInterestValidator.canonicalKey(it) } !=
            sanitizedInitial.map { ManualInterestValidator.canonicalKey(it) } ||
            topics.map { ManualInterestValidator.normalizeTopic(it) } != sanitizedInitial
    }

    fun tryAddTopic() {
        if (!enabled) return
        when (val result = ManualInterestValidator.validateCandidate(newTopicInput, topics, maxCount)) {
            is TopicValidationResult.Valid -> {
                topics = topics + result.normalized
                newTopicInput = ""
                inputError = null
                saveFeedbackError = null
            }
            TopicValidationResult.Empty -> {
                inputError = "Inserisci un argomento non vuoto."
            }
            TopicValidationResult.TooShort -> {
                inputError = "Minimo ${ManualInterestValidator.MIN_TOPIC_LENGTH} caratteri."
            }
            TopicValidationResult.TooLong -> {
                inputError = "Massimo ${ManualInterestValidator.MAX_TOPIC_LENGTH} caratteri."
            }
            TopicValidationResult.InvalidCharacters -> {
                inputError = "I caratteri '{' e '}' non sono consentiti."
            }
            TopicValidationResult.Duplicate -> {
                inputError = "Questo interesse è già presente."
            }
            TopicValidationResult.LimitReached -> {
                inputError = "Hai raggiunto il limite massimo di $maxCount interessi."
            }
        }
    }

    fun tryCommitInlineEdit(index: Int) {
        if (!enabled || index !in topics.indices) return
        when (
            val result = ManualInterestValidator.validateCandidate(
                raw = editingText,
                existingTopics = topics,
                maxCount = maxCount,
                excludeIndex = index
            )
        ) {
            is TopicValidationResult.Valid -> {
                topics = topics.toMutableList().apply { this[index] = result.normalized }
                editingIndex = null
                editingText = ""
                editError = null
                saveFeedbackError = null
            }
            TopicValidationResult.Empty -> editError = "Inserisci un argomento non vuoto."
            TopicValidationResult.TooShort -> editError = "Minimo ${ManualInterestValidator.MIN_TOPIC_LENGTH} caratteri."
            TopicValidationResult.TooLong -> editError = "Massimo ${ManualInterestValidator.MAX_TOPIC_LENGTH} caratteri."
            TopicValidationResult.InvalidCharacters -> editError = "I caratteri '{' e '}' non sono consentiti."
            TopicValidationResult.Duplicate -> editError = "Questo interesse è già presente."
            TopicValidationResult.LimitReached -> editError = "Limite massimo raggiunto."
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!helperNotice.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = helperNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Selezionati: ${topics.size}/$maxCount (minimo $minCount)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (topics.size < minCount) {
                Text(
                    text = "Aggiungi almeno ${minCount - topics.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        if (showCuratedSuggestions) {
            Text(
                text = "Suggerimenti rapidi:",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ManualInterestValidator.CURATED_TOPICS.forEach { suggestion ->
                    val suggestionKey = ManualInterestValidator.canonicalKey(suggestion)
                    val isSelected = topics.any { ManualInterestValidator.canonicalKey(it) == suggestionKey }
                    val chipEnabled = enabled && editingIndex == null && (isSelected || topics.size < maxCount)
                    FilterChip(
                        selected = isSelected,
                        enabled = chipEnabled,
                        onClick = {
                            if (isSelected) {
                                topics = topics.filterNot {
                                    ManualInterestValidator.canonicalKey(it) == suggestionKey
                                }
                            } else if (topics.size < maxCount) {
                                topics = topics + suggestion
                            }
                            inputError = null
                            saveFeedbackError = null
                        },
                        label = {
                            Text(
                                text = if (isSelected) "✓ $suggestion" else suggestion,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    )
                }
            }
        }

        // Campo aggiunta interesse manuale
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newTopicInput,
                onValueChange = {
                    newTopicInput = it
                    inputError = null
                    saveFeedbackError = null
                },
                enabled = enabled && editingIndex == null,
                singleLine = true,
                label = { Text("Aggiungi interesse (es. Fotografia analogica)") },
                isError = inputError != null,
                supportingText = inputError?.let { msg -> { Text(msg) } },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { tryAddTopic() }),
                modifier = Modifier.weight(1f)
            )

            OutlinedButton(
                onClick = { tryAddTopic() },
                enabled = enabled && editingIndex == null && newTopicInput.isNotBlank() && topics.size < maxCount,
                modifier = Modifier.padding(top = 8.dp)
            ) {
                Text("Aggiungi")
            }
        }

        // Elenco interessi attuali modificabili
        if (topics.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                topics.forEachIndexed { index, topic ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (editingIndex == index) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = editingText,
                                    onValueChange = {
                                        editingText = it
                                        editError = null
                                    },
                                    enabled = enabled,
                                    singleLine = true,
                                    label = { Text("Modifica argomento") },
                                    isError = editError != null,
                                    supportingText = editError?.let { msg -> { Text(msg) } },
                                    keyboardOptions = KeyboardOptions(
                                        autoCorrectEnabled = false,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { tryCommitInlineEdit(index) }),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = {
                                            editingIndex = null
                                            editingText = ""
                                            editError = null
                                        }
                                    ) {
                                        Text("✕ Annulla")
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Button(
                                        onClick = { tryCommitInlineEdit(index) },
                                        enabled = enabled
                                    ) {
                                        Text("✓ Conferma")
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = topic,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState())
                                )
                                TextButton(
                                    onClick = {
                                        editingIndex = index
                                        editingText = topic
                                        editError = null
                                    },
                                    enabled = enabled && editingIndex == null
                                ) {
                                    Text("Modifica", style = MaterialTheme.typography.labelMedium)
                                }
                                TextButton(
                                    onClick = {
                                        topics = topics.filterIndexed { i, _ -> i != index }
                                        saveFeedbackError = null
                                    },
                                    enabled = enabled && editingIndex == null
                                ) {
                                    Text(
                                        "✕",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (saveFeedbackError != null) {
            Text(
                text = saveFeedbackError ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        val canSave = enabled &&
            editingIndex == null &&
            topics.size in minCount..maxCount &&
            (!requireChanges || hasChanges)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Annulla")
                }
            }

            Button(
                onClick = {
                    when (val result = onSave(topics)) {
                        is BatchValidationResult.Valid -> {
                            saveFeedbackError = null
                        }
                        is BatchValidationResult.TooFew -> {
                            saveFeedbackError = "Seleziona almeno ${result.minCount} interessi."
                        }
                        is BatchValidationResult.TooMany -> {
                            saveFeedbackError = "Massimo ${result.maxCount} interessi consentiti."
                        }
                        is BatchValidationResult.InvalidTopic -> {
                            saveFeedbackError = "Uno degli argomenti non è valido o è duplicato."
                        }
                    }
                },
                enabled = canSave,
                modifier = Modifier.weight(1.4f)
            ) {
                Text(saveButtonLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
