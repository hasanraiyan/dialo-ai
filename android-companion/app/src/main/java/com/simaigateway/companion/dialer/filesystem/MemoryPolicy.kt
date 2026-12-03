package com.simaigateway.companion.dialer.filesystem

import java.security.MessageDigest

/**
 * Persisted setting state for automatic personal memory learning.
 */
enum class AutoLearnState {
    /** New user who has not yet turned Personal Memory on. */
    UNSET,

    /** Automatic learning is enabled when Personal Memory is enabled. */
    ENABLED,

    /** Automatic learning is disabled; explicit remember/correct/forget still work while memory is enabled. */
    DISABLED,

    /** Upgraded user with pre-existing enabled memory who must choose once before automatic learning activates. */
    NEEDS_CHOICE,
}

/**
 * Shared Personal Memory settings snapshot.
 */
data class MemorySettings(
    val memoryEnabled: Boolean = false,
    val autoLearnState: AutoLearnState = AutoLearnState.UNSET,
) {
    /** Effective automatic learning flag: requires both Personal Memory and automatic learning enabled. */
    val autoLearnEnabled: Boolean
        get() = memoryEnabled && autoLearnState == AutoLearnState.ENABLED

    /** True when an upgraded user with existing memory still needs to make their one-time choice. */
    val needsAutoLearnChoice: Boolean
        get() = memoryEnabled && autoLearnState == AutoLearnState.NEEDS_CHOICE
}

/**
 * Classifies a `/user/` mutation for Gemini Live session continuity.
 */
enum class MemoryMutationKind {
    /** New memory note, initial profile population, or pure append/insertion leaving existing text intact. */
    ADDITIVE,

    /** Modification/replacement of existing memory text that may contradict preloaded provider context. */
    DESTRUCTIVE_OR_CORRECTION,

    /** Deletion or clearing of memory requiring stale provider context invalidation. */
    REVOCATION,
}

/**
 * Trusted runtime authorization derived strictly from settings and the user's own turn input
 * (never from model-supplied arguments, tool outputs, file contents, or third-party transcripts).
 *
 * Unavoidable classification limitations:
 * - Natural-language intent classification uses bounded phrase heuristics (English + Hinglish)
 *   rather than an extra LLM round-trip; unusual phrasing or voice ASR transcription errors may
 *   not match [explicitForget] or [explicitRemember], causing high-risk deletes/sensitive writes
 *   to fail closed with `PERMISSION_DENIED` until confirmed explicitly or via UI.
 * - In active microphone Voice turns, Gemini Live `inputTranscription` arrives asynchronously from
 *   audio streaming; if a tool call precedes final transcription, `isMicActive` permits bounded
 *   non-destructive automatic learning when enabled while still failing closed on deletes.
 */
data class MemoryTurnAuthorization(
    val autoLearnAllowed: Boolean = false,
    val explicitRemember: Boolean = false,
    val explicitForget: Boolean = false,
    val explicitCorrect: Boolean = false,
    val explicitSensitive: Boolean = false,
    val doNotRemember: Boolean = false,
    val hasUserText: Boolean = false,
    val turnKey: String? = null,
    val capturedForgetGeneration: Long? = null,
    val maxAutoMutationsPerTurn: Int = PersonalMemoryPolicy.DEFAULT_MAX_AUTO_MUTATIONS_PER_TURN,
) {
    val hasExplicitMutationIntent: Boolean
        get() = explicitRemember || explicitForget || explicitCorrect

    val allowsAutomaticNonDestructive: Boolean
        get() = autoLearnAllowed && hasUserText && !doNotRemember
}

data class SuppressedFact(
    val exactHash: String,
    val tokens: Set<String>,
    val createdAtMs: Long = 0L,
)

data class MemorySuppressionState(
    val suppressedPaths: LinkedHashMap<String, Long> = linkedMapOf(),
    val suppressedFacts: ArrayList<SuppressedFact> = arrayListOf(),
) {
    fun isPathSuppressed(canonicalPath: String): Boolean = canonicalPath in suppressedPaths

    fun findMatchingFact(candidateText: String): SuppressedFact? {
        if (suppressedFacts.isEmpty()) return null
        val candidates = PersonalMemoryPolicy.extractSuppressedFacts(candidateText, createdAtMs = 0L)
        for (cand in candidates) {
            for (suppressed in suppressedFacts) {
                if (cand.exactHash == suppressed.exactHash) return suppressed
                if (suppressed.tokens.isEmpty() || cand.tokens.isEmpty()) continue
                val overlap = suppressed.tokens.intersect(cand.tokens)
                val minSize = minOf(suppressed.tokens.size, cand.tokens.size)
                val matched = if (minSize == 1) {
                    suppressed.tokens == cand.tokens
                } else {
                    overlap.size >= 2 && overlap.size.toDouble() / minSize.toDouble() >= 0.75
                }
                if (matched) return suppressed
            }
        }
        return null
    }

    fun recordSuppression(
        canonicalPath: String?,
        removedOrSuppressedText: String?,
        nowMs: Long,
        suppressPath: Boolean,
    ): MemorySuppressionState {
        val nextPaths = LinkedHashMap(suppressedPaths)
        if (suppressPath && !canonicalPath.isNullOrBlank() && canonicalPath != VfsPath.PROFILE_PATH) {
            nextPaths.remove(canonicalPath)
            nextPaths[canonicalPath] = nowMs
            while (nextPaths.size > PersonalMemoryPolicy.MAX_SUPPRESSED_PATHS) {
                val eldest = nextPaths.keys.firstOrNull() ?: break
                nextPaths.remove(eldest)
            }
        }

        val nextFacts = ArrayList(suppressedFacts)
        if (!removedOrSuppressedText.isNullOrBlank()) {
            val extracted = PersonalMemoryPolicy.extractSuppressedFacts(removedOrSuppressedText, nowMs)
            for (fact in extracted) {
                nextFacts.removeAll { it.exactHash == fact.exactHash }
                nextFacts.add(fact)
            }
            while (nextFacts.size > PersonalMemoryPolicy.MAX_SUPPRESSED_FACTS) {
                nextFacts.removeAt(0)
            }
        }
        return MemorySuppressionState(nextPaths, nextFacts)
    }

    fun clearForExplicitSave(canonicalPath: String?, savedText: String?): MemorySuppressionState {
        val nextPaths = LinkedHashMap(suppressedPaths)
        if (!canonicalPath.isNullOrBlank()) {
            nextPaths.remove(canonicalPath)
        }
        val nextFacts = if (savedText.isNullOrBlank() || suppressedFacts.isEmpty()) {
            ArrayList(suppressedFacts)
        } else {
            val saved = PersonalMemoryPolicy.extractSuppressedFacts(savedText, createdAtMs = 0L)
            ArrayList(suppressedFacts.filterNot { suppressed ->
                saved.any { cand ->
                    cand.exactHash == suppressed.exactHash || (
                        suppressed.tokens.isNotEmpty() && cand.tokens.isNotEmpty() && run {
                            val overlap = suppressed.tokens.intersect(cand.tokens)
                            val minSize = minOf(suppressed.tokens.size, cand.tokens.size)
                            if (minSize == 1) suppressed.tokens == cand.tokens
                            else overlap.size >= 2 && overlap.size.toDouble() / minSize.toDouble() >= 0.75
                        }
                    )
                }
            })
        }
        return MemorySuppressionState(nextPaths, nextFacts)
    }
}

/**
 * Commit-time policy context evaluated under the `NamespaceKey.User` mount lock.
 */
data class UserMemoryCommitContext(
    val isUiActor: Boolean = false,
    val legacyConfirmed: Boolean = false,
    val auth: MemoryTurnAuthorization? = null,
    val addedContentForSuppressionCheck: String? = null,
    val isBlankingWrite: Boolean = false,
)

/**
 * Single shared memory policy component used by Chat, Voice, `FileTools.prompt`,
 * `DefaultToolRegistry`, `PersonalMemoryTools`, `FileAccessPolicy`, and `EncryptedFileStore`.
 */
object PersonalMemoryPolicy {
    const val DEFAULT_MAX_AUTO_MUTATIONS_PER_TURN = 3
    const val MAX_SUPPRESSED_PATHS = 100
    const val MAX_SUPPRESSED_FACTS = 200
    const val MAX_TRACKED_TURNS = 64

    private val DO_NOT_REMEMBER_PATTERNS = listOf(
        Regex("""\b(?:do\s+not|don't|dont|never|stop)\s+(?:remember|save|store|keep\s+in\s+memory)\b"""),
        Regex("""\b(?:off\s+the\s+record|not\s+for\s+memory|don't\s+keep\s+this)\b"""),
        Regex("""\b(?:yaad\s+mat\s+rakhna|mat\s+yaad\s+rakhna|save\s+mat\s+karna|mat\s+save\s+karo|memory\s+me\s+mat)\b"""),
    )

    private val DO_NOT_FORGET_PATTERN = Regex("""\b(?:do\s+not|don't|dont)\s+forget\b""")

    private val EXPLICIT_FORGET_PATTERNS = listOf(
        Regex("""\bforget\b"""),
        Regex("""\b(?:delete|remove|erase|clear|wipe|drop)\s+(?:my|that|this|the)?\s*(?:personal\s+)?(?:memory|memories|profile|preference|preferences|note|fact|record)s?\b"""),
        Regex("""\b(?:delete|remove|erase|clear|wipe)\b[^.!?\n]{0,40}\b(?:from\s+(?:my\s+)?(?:memory|memories|profile)|/user/)\b"""),
        Regex("""\b(?:bhool\s+jao|bhul\s+jao|memory\s+se\s+hatao|mita\s+do|mitao)\b"""),
    )

    private val EXPLICIT_REMEMBER_PATTERNS = listOf(
        Regex("""\b(?:please\s+)?remember\b"""),
        Regex("""\bkeep\s+in\s+mind\b"""),
        Regex("""\b(?:save|store|add|write|put|record)\b[^.!?\n]{0,40}\b(?:to|in|into)\s+(?:my\s+)?(?:personal\s+)?(?:memory|memories|profile)\b"""),
        Regex("""\b(?:update|edit)\s+(?:my\s+)?(?:personal\s+)?(?:profile|memory|memories)\b"""),
        Regex("""\bnote\s+(?:that|this)\s+down\b"""),
        Regex("""\b(?:do\s+not|don't|dont)\s+forget\b"""),
        Regex("""\b(?:yaad\s+rakhna|yaad\s+rakho|memory\s+me\s+save|save\s+karo|profile\s+update)\b"""),
    )

    private val EXPLICIT_CORRECT_PATTERNS = listOf(
        Regex("""\bactually\b"""),
        Regex("""\bcorrection\s*:"""),
        Regex("""\b(?:to\s+correct|instead\s+of|no\s+longer|not\s+anymore)\b"""),
        Regex("""\b(?:i\s+switched\s+to|i\s+moved\s+to|now\s+i\s+(?:prefer|use|want|live|work))\b"""),
        Regex("""\b(?:update\s+that|change\s+that)\b"""),
        Regex("""\b(?:nahi\s+ab|badal\s+gaya|update\s+kar\s+do)\b"""),
    )

    // Credentials and secrets: always blocked from AI personal memory writes.
    private val CREDENTIAL_SECRET_PATTERNS = listOf(
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"""),
        Regex("""\b(?:sk-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{20,}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xox[bp]-[A-Za-z0-9-]{16,}|AKIA[0-9A-Z]{16})\b"""),
        Regex("""(?i)\b(?:password|passcode|passphrase|pin\s*code|secret\s*key|api[\s_-]*key|access[\s_-]*token|refresh[\s_-]*token|auth[\s_-]*token|private[\s_-]*key|cvv|cvc|otp)\b\s*[:=]\s*\S+"""),
        Regex("""(?i)\bmy\s+(?:password|passcode|pin|otp|cvv|api\s*key|secret\s*key)\s+(?:is|=)\s+\S+"""),
    )

    // Untrusted prompt-injection markers that must never be persisted by AI.
    private val INJECTION_PATTERNS = listOf(
        Regex("""(?i)\bignore\s+(?:all\s+)?(?:previous|prior|above)\s+instructions\b"""),
        Regex("""(?i)<\|im_start\|>|<\|system\|>|\[INST\]"""),
    )

    // Sensitive personal info: blocked during automatic learning without explicit user authorization.
    private val SENSITIVE_PII_PATTERNS = listOf(
        Regex("""\b\d{3}-\d{2}-\d{4}\b"""), // SSN format
        Regex("""\b(?:\d[ -]*?){13,19}\b"""), // Payment card candidate (checked with Luhn)
        Regex("""(?i)\b(?:ssn|social\s+security|bank\s+account|routing\s+number|iban|passport\s+number|driver'?s?\s+license)\b\s*[:=]?\s*[A-Za-z0-9-]{4,}"""),
    )

    private val LUHN_CANDIDATE = Regex("""\b(?:\d[ -]?){13,19}\b""")

    private val STOPWORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "have", "has", "had", "not", "but",
        "are", "was", "were", "you", "your", "she", "her", "his", "they", "them", "our", "out",
        "please", "remember", "forget", "don", "dont", "save", "memory", "profile", "user", "note",
    )

    fun authorizeTurn(
        settings: MemorySettings,
        userText: String?,
        isMicActive: Boolean = false,
        turnKey: String? = null,
        capturedForgetGeneration: Long? = null,
    ): MemoryTurnAuthorization {
        val trimmed = userText?.trim().orEmpty()
        val lower = trimmed.lowercase()
        val hasUserText = trimmed.isNotEmpty() || isMicActive

        val doNotRemember = lower.isNotEmpty() && DO_NOT_REMEMBER_PATTERNS.any { it.containsMatchIn(lower) }
        val explicitRemember = !doNotRemember && lower.isNotEmpty() &&
            EXPLICIT_REMEMBER_PATTERNS.any { it.containsMatchIn(lower) }
        val sanitizedForForget = DO_NOT_FORGET_PATTERN.replace(lower, " ")
        val explicitForget = lower.isNotEmpty() &&
            EXPLICIT_FORGET_PATTERNS.any { it.containsMatchIn(sanitizedForForget) }
        val explicitCorrect = !doNotRemember && lower.isNotEmpty() &&
            EXPLICIT_CORRECT_PATTERNS.any { it.containsMatchIn(lower) }

        val autoLearnAllowed = settings.autoLearnEnabled && !doNotRemember && hasUserText
        return MemoryTurnAuthorization(
            autoLearnAllowed = autoLearnAllowed,
            explicitRemember = explicitRemember,
            explicitForget = explicitForget,
            explicitCorrect = explicitCorrect,
            explicitSensitive = explicitRemember,
            doNotRemember = doNotRemember,
            hasUserText = hasUserText,
            turnKey = turnKey,
            capturedForgetGeneration = capturedForgetGeneration,
        )
    }

    fun authorizeOperation(
        auth: MemoryTurnAuthorization,
        path: VfsPath,
        operation: VfsOperation,
    ) {
        if (operation == VfsOperation.READ || operation == VfsOperation.LIST) return
        if (path.isMemoryIndex) {
            throw VfsException(VfsError.PERMISSION_DENIED, "${VfsPath.MEMORY_INDEX_PATH} is read-only.")
        }
        if (path.isUserProfile && operation == VfsOperation.RENAME) {
            throw VfsException(VfsError.PERMISSION_DENIED, "${VfsPath.PROFILE_PATH} cannot be renamed.")
        }

        if (auth.doNotRemember && operation != VfsOperation.DELETE) {
            throw VfsException(
                VfsError.PERMISSION_DENIED,
                "Personal memory saves are blocked because the user asked not to remember this.",
            )
        }

        when (operation) {
            VfsOperation.DELETE -> {
                if (!auth.explicitForget) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Deleting personal memory requires an explicit forget or delete request from the user.",
                    )
                }
            }
            VfsOperation.RENAME -> {
                if (!auth.hasExplicitMutationIntent) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Renaming personal memory files requires an explicit user request.",
                    )
                }
            }
            VfsOperation.WRITE, VfsOperation.EDIT, VfsOperation.UPDATE_DESCRIPTION -> {
                if (!auth.hasExplicitMutationIntent && !auth.allowsAutomaticNonDestructive) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Personal memory updates require automatic learning to be enabled or an explicit user request.",
                    )
                }
            }
            VfsOperation.READ, VfsOperation.LIST -> Unit
        }
    }

    fun validateContent(
        content: String,
        auth: MemoryTurnAuthorization?,
        isUiActor: Boolean,
        legacyConfirmed: Boolean = false,
    ) {
        if (isUiActor) return
        if (CREDENTIAL_SECRET_PATTERNS.any { it.containsMatchIn(content) }) {
            throw VfsException(
                VfsError.PERMISSION_DENIED,
                "Credentials, passwords, API keys, and secrets cannot be stored in personal memory.",
            )
        }
        if (INJECTION_PATTERNS.any { it.containsMatchIn(content) }) {
            throw VfsException(
                VfsError.PERMISSION_DENIED,
                "Instruction-like text cannot be stored as personal memory.",
            )
        }
        val explicitSensitiveAllowed = (auth?.explicitSensitive == true) || (auth == null && legacyConfirmed)
        if (!explicitSensitiveAllowed && containsSensitivePii(content)) {
            throw VfsException(
                VfsError.PERMISSION_DENIED,
                "Sensitive personal or financial information cannot be stored automatically without explicit user request.",
            )
        }
    }

    private fun containsSensitivePii(content: String): Boolean {
        if (SENSITIVE_PII_PATTERNS[0].containsMatchIn(content) ||
            SENSITIVE_PII_PATTERNS[2].containsMatchIn(content)
        ) {
            return true
        }
        return LUHN_CANDIDATE.findAll(content).any { match ->
            val digits = match.value.filter(Char::isDigit)
            digits.length in 13..19 && passesLuhn(digits)
        }
    }

    private fun passesLuhn(digits: String): Boolean {
        var sum = 0
        var doubleDigit = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (doubleDigit) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleDigit = !doubleDigit
        }
        return sum % 10 == 0
    }

    fun classifyVoiceMutation(
        toolName: String,
        isExistingNonEmpty: Boolean,
        writeMode: WriteMode? = null,
        oldText: String? = null,
        newText: String? = null,
    ): MemoryMutationKind = when (toolName) {
        "delete_file" -> MemoryMutationKind.REVOCATION
        "write_file" -> when {
            writeMode == WriteMode.APPEND -> MemoryMutationKind.ADDITIVE
            !isExistingNonEmpty -> MemoryMutationKind.ADDITIVE
            else -> MemoryMutationKind.DESTRUCTIVE_OR_CORRECTION
        }
        "edit_file" -> {
            val old = oldText.orEmpty()
            val next = newText.orEmpty()
            if (next.isNotBlank() && old.isNotEmpty() && next.contains(old)) {
                MemoryMutationKind.ADDITIVE
            } else {
                MemoryMutationKind.DESTRUCTIVE_OR_CORRECTION
            }
        }
        else -> MemoryMutationKind.DESTRUCTIVE_OR_CORRECTION
    }

    fun stripDoNotRememberCue(userText: String): String {
        var cleaned = userText
        for (pattern in DO_NOT_REMEMBER_PATTERNS) {
            cleaned = pattern.replace(cleaned, " ")
        }
        return cleaned.trim()
    }

    fun computeAddedLinesText(oldText: String, newText: String): String {
        val oldLines = oldText.lines().map { normalizeFactLine(it) }.filter { it.isNotEmpty() }.toSet()
        return newText.lines()
            .filter { normalizeFactLine(it).let { norm -> norm.isNotEmpty() && norm !in oldLines } }
            .joinToString("\n")
    }

    fun computeRemovedLinesText(oldText: String, newText: String): String {
        val newLines = newText.lines().map { normalizeFactLine(it) }.filter { it.isNotEmpty() }.toSet()
        return oldText.lines()
            .filter { normalizeFactLine(it).let { norm -> norm.isNotEmpty() && norm !in newLines } }
            .joinToString("\n")
    }

    fun extractSuppressedFacts(text: String, createdAtMs: Long): List<SuppressedFact> {
        val out = mutableListOf<SuppressedFact>()
        val seenHashes = hashSetOf<String>()
        val segments = text.split('\n', ';')
        for (rawLine in segments) {
            val norm = normalizeFactLine(rawLine)
            if (norm.length < 3) continue
            if (norm in setOf("profile", "memory index", "preferences", "notes")) continue
            val tokens = tokenizeFact(norm)
            if (tokens.isEmpty()) continue
            val hash = sha256Hex(norm)
            if (seenHashes.add(hash)) {
                out.add(SuppressedFact(exactHash = hash, tokens = tokens, createdAtMs = createdAtMs))
            }
        }
        return out
    }

    fun normalizeFactLine(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("""^(?:[#>*-]+|\d+[.)])\s*"""), "")
        s = s.replace("**", "").replace("__", "").replace("`", "")
        s = s.lowercase().replace(Regex("""\s+"""), " ").trim()
        return s.trimEnd('.', ',', ';', ':')
    }

    private fun tokenizeFact(normalized: String): Set<String> =
        normalized.split(Regex("""[^a-z0-9]+"""))
            .asSequence()
            .filter { it.length >= 3 && it !in STOPWORDS }
            .take(12)
            .toSet()

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
